// SPDX-License-Identifier: GPL-3.0-or-later
#include <errno.h>
#include <jni.h>
#include <libusb.h>
#include <stdbool.h>
#include <time.h>
#include "fm.h"

#define SDR6(name) Java_fm_heterodyne_app_sdr_SdrNative_##name
enum { IQ_BYTES = 16384 };

/* The SdrNative monitor serializes calls. Only the Java AtomicBoolean can
 * change concurrently. The Java connection owns the fd until close returns. */
static struct sdr_session {
    libusb_context *ctx;
    libusb_device_handle *usb;
    bool claimed, failed;
    uint8_t r10;
    jlong id;
    jobject attached;
    jmethodID get;
} session;

static bool connected(JNIEnv *env)
{
    if (session.failed) return false;
    jboolean value = (*env)->CallBooleanMethod(env, session.attached, session.get);
    session.failed = (*env)->ExceptionCheck(env) || !value;
    return !session.failed;
}

static int control(void *ctx, uint8_t type, uint16_t value, uint16_t index,
                   uint8_t *bytes, uint16_t length)
{
    if (!connected(ctx)) return -1;
    int n = libusb_control_transfer(session.usb, type, 0, value, index, bytes, length, 300);
    session.failed = n != length;
    return connected(ctx) ? 0 : -1;
}

static void delay_ms(unsigned ms)
{
    struct timespec delay = {.tv_nsec = ms * 1000000L};
    while (nanosleep(&delay, &delay) < 0) {
        if (errno == EINTR) continue;
        session.failed = true;
        return;
    }
}

/* Examine libusb's cached descriptors. No second GET_CONFIGURATION. */
static bool mapped(void)
{
    libusb_device *dev = libusb_get_device(session.usb);
    struct libusb_device_descriptor d;
    struct libusb_config_descriptor *cfg;
    if (libusb_get_device_descriptor(dev, &d) || d.idVendor != 0x0bda ||
        d.idProduct != 0x2838 || d.bNumConfigurations != 1 ||
        libusb_get_active_config_descriptor(dev, &cfg)) return false;
    bool ok = cfg->bConfigurationValue == 1 && cfg->bNumInterfaces == 2 &&
              cfg->interface[0].num_altsetting == 1;
    if (ok) {
        const struct libusb_interface_descriptor *iface = cfg->interface[0].altsetting;
        ok = iface->bInterfaceNumber == 0 && iface->bAlternateSetting == 0 &&
             iface->bNumEndpoints == 1 && iface->endpoint[0].bEndpointAddress == 0x81 &&
             iface->endpoint[0].bmAttributes == LIBUSB_TRANSFER_TYPE_BULK &&
             iface->endpoint[0].wMaxPacketSize == 512;
    }
    libusb_free_config_descriptor(cfg);
    return ok;
}

static bool release(JNIEnv *env)
{
    bool ok = !session.claimed || libusb_release_interface(session.usb, 0) == 0;
    if (session.usb) libusb_close(session.usb);
    if (session.ctx) libusb_exit(session.ctx);
    if (session.attached) (*env)->DeleteGlobalRef(env, session.attached);
    session = (struct sdr_session){0};
    return ok;
}

JNIEXPORT jlong JNICALL SDR6(open)(JNIEnv *env, jobject self, jint fd, jint khz, jobject attached)
{
    (void)self;
    static jlong next;
    if (session.id || fd < 0 || !fm_valid_khz(khz) || !attached) return 0;
    jclass cls = (*env)->GetObjectClass(env, attached);
    if (!cls) return 0;
    session.get = (*env)->GetMethodID(env, cls, "get", "()Z");
    if (!session.get) return 0;
    session.attached = (*env)->NewGlobalRef(env, attached);
    const struct libusb_init_option option = {.option = LIBUSB_OPTION_NO_DEVICE_DISCOVERY};
    const fm_io io = {env, control, delay_ms};
    if (!session.attached || !connected(env) || libusb_init_context(&session.ctx, &option, 1) ||
        !connected(env) || libusb_wrap_sys_device(session.ctx, fd, &session.usb) ||
        !mapped() || !connected(env) || libusb_claim_interface(session.usb, 0)) goto fail;
    session.claimed = true;
    if (fm_start(&io, &session.r10, khz)) goto fail;
    next = next == INT64_MAX ? 1 : next + 1;
    session.id = next;
    return session.id;
fail:
    release(env);
    return 0;
}

JNIEXPORT jboolean JNICALL SDR6(tune)(JNIEnv *env, jobject self, jlong id, jint khz)
{
    (void)self;
    if (!id || id != session.id || !connected(env)) return JNI_FALSE;
    const fm_io io = {env, control, delay_ms};
    session.failed = fm_retune(&io, &session.r10, khz) != 0;
    return !session.failed;
}

JNIEXPORT jint JNICALL SDR6(read)(JNIEnv *env, jobject self, jlong id, jbyteArray out)
{
    (void)self;
    if (!id || id != session.id || !connected(env)) return -1;
    unsigned char data[IQ_BYTES];
    int n = 0;
    session.failed = !out || (*env)->GetArrayLength(env, out) != IQ_BYTES ||
        libusb_bulk_transfer(session.usb, 0x81, data, IQ_BYTES, &n, 500) || n != IQ_BYTES;
    if (!connected(env)) return -1;
    (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *)data);
    session.failed = (*env)->ExceptionCheck(env);
    return session.failed ? -1 : n;
}

JNIEXPORT jboolean JNICALL SDR6(close)(JNIEnv *env, jobject self, jlong id, jboolean online)
{
    (void)self;
    if (!id || id != session.id) return JNI_FALSE;
    const fm_io io = {env, control, delay_ms};
    bool ok = online && connected(env) && !fm_stop(&io);
    return release(env) && ok;
}
