/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef SDR6_WIN_BENCH_H
#define SDR6_WIN_BENCH_H

#include <windows.h>
#include <winusb.h>

#ifndef _WIN64
#error Build the x64 stand.
#endif

/* Call signatures match WinUSB and CancelIoEx. This executable supplies only
 * a model of MI_00. It has no USB device discovery or device-path input. */
typedef BOOL (WINAPI *initialize_fn)(HANDLE, PWINUSB_INTERFACE_HANDLE);

struct bench_api {
    initialize_fn initialize;
    BOOL (WINAPI *interface_settings)(WINUSB_INTERFACE_HANDLE, UCHAR, PUSB_INTERFACE_DESCRIPTOR);
    BOOL (WINAPI *query_pipe)(WINUSB_INTERFACE_HANDLE, UCHAR, UCHAR, PWINUSB_PIPE_INFORMATION);
    BOOL (WINAPI *control)(WINUSB_INTERFACE_HANDLE, WINUSB_SETUP_PACKET, PUCHAR, ULONG, PULONG, LPOVERLAPPED);
    BOOL (WINAPI *complete)(WINUSB_INTERFACE_HANDLE, LPOVERLAPPED, PULONG, BOOL);
    BOOL (WINAPI *free_interface)(WINUSB_INTERFACE_HANDLE);
    BOOL (WINAPI *cancel)(HANDLE, LPOVERLAPPED);
    ULONGLONG (WINAPI *now_us)(void);
    DWORD (WINAPI *wait_event)(HANDLE, DWORD);
    BOOL (*admitted)(HANDLE file); /* Identified session, still present, tuner idle. */
};

struct bench_result {
    DWORD operation_error;
    DWORD cancel_error;
    DWORD drain_error;
    DWORD free_error;
    DWORD close_error;
};

/* Takes ownership of the supplied file handle. */
struct bench_result run_cycle(const struct bench_api *api, HANDLE file);
#endif
