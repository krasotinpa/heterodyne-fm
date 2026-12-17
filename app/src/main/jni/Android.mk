LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := usbiso
LOCAL_SRC_FILES := usbiso.c
LOCAL_CFLAGS := -O2 -Wall -Wextra -Werror
include $(BUILD_SHARED_LIBRARY)

RTL := ../../../../third_party/rtl
USB := $(RTL)/libusb

include $(CLEAR_VARS)
LOCAL_MODULE := libusb1.0
LOCAL_SRC_FILES := $(addprefix $(USB)/libusb/,core.c descriptor.c hotplug.c io.c strerror.c sync.c \
    os/events_posix.c os/linux_netlink.c os/linux_usbfs.c os/threads_posix.c)
LOCAL_C_INCLUDES := $(LOCAL_PATH)/$(USB)/android $(LOCAL_PATH)/$(USB)/libusb $(LOCAL_PATH)/$(USB)/libusb/os
LOCAL_EXPORT_C_INCLUDES := $(LOCAL_PATH)/$(USB)/libusb
LOCAL_CFLAGS := -fvisibility=hidden -pthread
LOCAL_LDLIBS := -llog
include $(BUILD_SHARED_LIBRARY)

include $(CLEAR_VARS)
LOCAL_MODULE := rtlsdr
LOCAL_SRC_FILES := $(RTL)/fm.c
LOCAL_EXPORT_C_INCLUDES := $(LOCAL_PATH)/$(RTL)
LOCAL_CFLAGS := -fvisibility=hidden -Wall -Wextra -Werror
include $(BUILD_STATIC_LIBRARY)

include $(CLEAR_VARS)
LOCAL_MODULE := sdr6
LOCAL_SRC_FILES := sdr6.c
LOCAL_STATIC_LIBRARIES := rtlsdr
LOCAL_SHARED_LIBRARIES := libusb1.0
LOCAL_CFLAGS := -fvisibility=hidden -Wall -Wextra -Werror
include $(BUILD_SHARED_LIBRARY)
