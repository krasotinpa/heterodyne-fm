/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef SDR6_WIN_BENCH_H
#define SDR6_WIN_BENCH_H

#include <windows.h>
#include <winusb.h>

#ifndef _WIN64
#error Build the x64 stand.
#endif

/* Split whole seconds before multiplying to avoid overflow on long uptimes. */
static inline ULONGLONG counter_us(LARGE_INTEGER counter, LARGE_INTEGER frequency)
{
    return (ULONGLONG)(counter.QuadPart / frequency.QuadPart) * 1000000 +
           (ULONGLONG)(counter.QuadPart % frequency.QuadPart) * 1000000 / (ULONGLONG)frequency.QuadPart;
}

/* Both programs use the Windows ABI. Only windows.c binds the physical APIs. */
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
    BOOL (*step)(const char *format, ...);
    BOOL (*admitted)(HANDLE file); /* Same selected device and interface path. */
    BOOL (WINAPI *read_pipe)(WINUSB_INTERFACE_HANDLE, UCHAR, PUCHAR, ULONG, PULONG, LPOVERLAPPED);
    HANDLE (WINAPI *create)(LPCWSTR, DWORD, DWORD, LPSECURITY_ATTRIBUTES, DWORD, DWORD, HANDLE);
    BOOL (WINAPI *write)(HANDLE, LPCVOID, DWORD, LPDWORD, LPOVERLAPPED);
    BOOL (WINAPI *flush)(HANDLE);
    BOOL (WINAPI *close_iq)(HANDLE);
    void (*sleep_ms)(unsigned);
};

struct bench_result {
    DWORD operation_error;
    DWORD cancel_error;
    DWORD drain_error;
    DWORD free_error;
    DWORD close_error;
    DWORD event_error;
    ULONGLONG elapsed_us;
    ULONG count;
    BYTE config;
};

/* Takes ownership of the supplied file handle. */
struct bench_result run_cycle(const struct bench_api *api, HANDLE file);
#endif
