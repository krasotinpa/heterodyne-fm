// SPDX-License-Identifier: GPL-3.0-or-later
// Real libusb context, wrap, descriptor cache, claim, release and close over a fake fd.
#define _GNU_SOURCE
#include <assert.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/usbdevice_fs.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <unistd.h>
#include "../../main/jni/sdr6.c"

#define JNI_CALL(name) Java_fm_heterodyne_app_sdr_SdrNative_##name
#define OPEN(khz) JNI_CALL(open)(&env, NULL, fake_fd, khz, flag)
#define TUNE(khz) JNI_CALL(tune)(&env, NULL, h, khz)
#define READ() JNI_CALL(read)(&env, NULL, h, (jbyteArray)out)
#define CLOSE(connected) JNI_CALL(close)(&env, NULL, h, connected)

static int fake_fd, step, fail, claims, releases, trace, alive;
static enum { OK, ERROR, SHORT, LOST, CONFIG, BUSY, WRONG_ID, NO_LOCK, NO_CAL, RELEASE, FINE_LOW } mode;
static unsigned char out[16384];
static jobject flag = (jobject)&alive;
static jobject global(JNIEnv *e, jobject o) { return o; }
static void drop(JNIEnv *e, jobject o) { assert(o == flag); }
static jclass get_class(JNIEnv *e, jobject o) { return (jclass)o; }
static jmethodID method(JNIEnv *e, jclass c, const char *name, const char *sig) {
    assert(!strcmp(name, "get") && !strcmp(sig, "()Z"));
    return (jmethodID)c;
}
static jboolean attached(JNIEnv *e, jobject o, jmethodID m, ...) {
    assert(o == flag && m == (jmethodID)flag);
    return alive;
}
static jboolean exception(JNIEnv *e) { return JNI_FALSE; }
static jsize size(JNIEnv *e, jarray a) { return sizeof out; }
static void copy(JNIEnv *e, jbyteArray a, jsize start, jsize len, const jbyte *src) {
    assert(!start && len == sizeof out);
    memcpy(a, src, len);
}
static JNIEnv env = &(const struct JNINativeInterface_){
    .NewGlobalRef = global, .DeleteGlobalRef = drop, .GetObjectClass = get_class,
    .GetMethodID = method, .CallBooleanMethod = attached, .ExceptionCheck = exception,
    .GetArrayLength = size, .SetByteArrayRegion = copy
};

DIR *__wrap_opendir(const char *path) { abort(); }
int __wrap_nanosleep(const struct timespec *t, struct timespec *rem) {
    assert(!t->tv_sec && (t->tv_nsec == 1000000 || t->tv_nsec == 10000000));
    return 0;
}

static int result(int n) {
    assert(alive);
    if (++step == fail) {
        if (mode == LOST) alive = 0;
        if (mode == ERROR) { errno = EIO; return -1; }
        if (mode == SHORT) return n - 1;
    }
    return n;
}

int __wrap_ioctl(int fd, unsigned long op, ...) {
    assert(fd == fake_fd);
    va_list ap;
    va_start(ap, op);
    void *p = va_arg(ap, void *);
    va_end(ap);
    switch (op) {
    case USBDEVFS_CONNECTINFO:
        ((struct usbdevfs_connectinfo *)p)->devnum = 3;
        return 0;
    case USBDEVFS_GET_SPEED: return 3;
    case USBDEVFS_GET_CAPABILITIES: return 0;
    case USBDEVFS_CONTROL: {
        struct usbdevfs_ctrltransfer *t = p;
        assert(!step && t->bRequestType == 0x80 && t->bRequest == 8 && !t->wValue &&
               !t->wIndex && t->wLength == 1 && t->timeout == 1000);
        *(unsigned char *)t->data = mode == CONFIG ? 2 : 1;
        return result(1);
    }
    case USBDEVFS_CLAIMINTERFACE:
        assert(alive && step == 1 && !*(unsigned *)p && ++claims == 1);
        if (mode == BUSY) { errno = EBUSY; return -1; }
        return 0;
    case USBDEVFS_RELEASEINTERFACE:
        assert(!*(unsigned *)p && claims == 1 && ++releases == 1);
        if (mode == RELEASE) { errno = ENODEV; return -1; }
        return 0;
    default: abort();
    }
}

int __wrap_libusb_control_transfer(libusb_device_handle *dev, uint8_t type, uint8_t request,
    uint16_t val, uint16_t idx, unsigned char *data, uint16_t n, unsigned timeout) {
    assert(claims && !releases && !request && timeout == 300 && n > 0 && n <= 8);
    if (trace == 2 && idx == 0x610 && n == 2 &&
        (data[0] == 0x1b || data[0] == 0x14 || data[0] == 0x16 || data[0] == 0x15))
        printf("%02x%02x%c", data[0], data[1], data[0] == 0x15 ? '\n' : ' ');
    if (trace == 1) {
        printf("%02x %04x %04x %u ", type, val, idx, n);
        if (type == 0x40) for (int i = 0; i < n; i++) printf("%02x", data[i]);
        else putchar('-');
        putchar('\n');
    }
    if (mode == FINE_LOW && step == 213)
        assert(type == 0x40 && n == 2 && data[0] == 0x10 && data[1] == 0xa4);
    if (type == 0xc0) {
        if (idx == 0x600) {
            assert(val == 0x34 && (n == 1 || n == 3 || n == 5));
            unsigned char raw[] = {mode == WRONG_ID && step + 1 == fail ? 0x68 : 0x69,
                                   0, mode == NO_LOCK ? 0 : 2, 0, mode == NO_CAL ? 4 : mode == FINE_LOW ? 0x80 : 0x84};
            memcpy(data, raw, n);
        } else {
            assert(val == 0x120 && idx == 0xa && n == 1);
            data[0] = 0xde;
        }
    }
    return result(n);
}

int __wrap_libusb_bulk_transfer(libusb_device_handle *dev, unsigned char ep,
    unsigned char *data, int n, int *done, unsigned timeout) {
    assert(claims && !releases && ep == 0x81 && n == sizeof out && timeout == 500);
    memset(data, 0x55, n);
    *done = result(n);
    return *done < 0 ? LIBUSB_ERROR_TIMEOUT : 0;
}

static void reset(int scenario, int at) {
    mode = scenario;
    fail = at;
    step = claims = releases = trace = 0;
    alive = 1;
    assert(fcntl(fake_fd, F_GETFD) >= 0);
}

int main(void) {
    static const unsigned char descriptors[] = {
        18,1,0,2,0,0,0,64,0xda,0x0b,0x38,0x28,0,1,1,2,3,1,
        9,2,34,0,2,1,4,0x80,250, 9,4,0,0,1,255,255,255,5,
        7,5,0x81,2,0,2,0, 9,4,1,0,0,255,255,255,5
    };
    fake_fd = memfd_create("SDR6", MFD_CLOEXEC);
    assert(fake_fd >= 0);
    assert(write(fake_fd, descriptors, sizeof descriptors) == sizeof descriptors);
    reset(OK, 0);
    alive = 0;
    assert(!OPEN(90300) && !step);
    alive = 1;
    assert(!OPEN(87400) && !OPEN(87501) && !OPEN(108100) && !step);
    trace = 1;
    jlong h = OPEN(90300);
    assert(h && step == 208 && !OPEN(90300));
    assert(READ() == sizeof out && out[16383] == 0x55);
    assert(TUNE(90300) && step == 234 && READ() == sizeof out);
    assert(CLOSE(1) && step == 251 && releases == 1 && !CLOSE(1));

    for (int scenario = ERROR; scenario <= LOST; ++scenario) {
        for (int at = 1; at <= 251; ++at) {
            reset(scenario, at);
            h = OPEN(90300);
            if (h) {
                if (READ() > 0 && TUNE(90300)) READ();
                assert(!CLOSE(1));
            }
            assert(step == at && claims == (at > 1) && releases == claims);
        }
    }
    reset(OK, 0);
    // Alter the endpoint address in the cached descriptors.
    unsigned char wrong = 0x82;
    assert(pwrite(fake_fd, &wrong, 1, 38) == 1);
    assert(!OPEN(90300) && step == 1 && !claims);
    assert(pwrite(fake_fd, descriptors + 38, 1, 38) == 1);
    reset(CONFIG, 0);
    assert(!OPEN(90300) && !claims);
    reset(BUSY, 0);
    assert(!OPEN(90300) && step == 1 && claims && !releases);
    reset(WRONG_ID, 88);
    assert(!OPEN(90300) && step == 88 && releases);
    reset(WRONG_ID, 203);
    assert(!OPEN(90300) && step == 203 && releases);
    reset(NO_LOCK, 0);
    assert(!OPEN(90300) && step == 125 && releases);
    reset(NO_CAL, 0);
    assert(!OPEN(90300) && step == 149 && releases);
    reset(OK, 0);
    h = OPEN(87500);
    assert(h);
    trace = 2;
    for (int khz = 87500; khz <= 108000; khz += 100) {
        int start = step;
        assert(TUNE(khz) && step == start + 25);
    }
    int start = step;
    assert(!TUNE(90001) && !TUNE(90300) && READ() < 0 && !CLOSE(1) && step == start);
    reset(FINE_LOW, 0);
    h = OPEN(90300);
    assert(h && TUNE(90300) && CLOSE(1));
    reset(OK, 0);
    h = OPEN(90300);
    mode = NO_LOCK;
    assert(!TUNE(90300) && !CLOSE(1) && step == 231 && releases);
    reset(OK, 0);
    h = OPEN(108000);
    assert(h && !CLOSE(0) && step == 208 && releases);
    reset(RELEASE, 0);
    h = OPEN(108000);
    assert(h && !CLOSE(1) && step == 224 && releases);
    assert(!close(fake_fd));
    fprintf(stderr, "SDR6 JNI: 206 frequencies, 753 interrupted sessions, lifecycle and guards OK\n");
}
