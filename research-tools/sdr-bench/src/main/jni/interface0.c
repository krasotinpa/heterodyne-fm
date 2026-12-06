/* SPDX-License-Identifier: GPL-3.0-or-later */
#include <jni.h>
#include <errno.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>

static int interface_zero(int fd, unsigned long request)
{
    unsigned interface_number = 0;
    return ioctl(fd, request, &interface_number) == 0 ? 0 : -errno;
}

JNIEXPORT jint JNICALL Java_fm_heterodyne_bench_InterfaceZero_claim(JNIEnv *env, jobject self, jint fd)
{
    (void)env;
    (void)self;
    return interface_zero(fd, USBDEVFS_CLAIMINTERFACE);
}

JNIEXPORT jint JNICALL Java_fm_heterodyne_bench_InterfaceZero_release(JNIEnv *env, jobject self, jint fd)
{
    (void)env;
    (void)self;
    return interface_zero(fd, USBDEVFS_RELEASEINTERFACE);
}
