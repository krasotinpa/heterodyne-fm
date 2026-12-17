/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef SDR6_READ_H
#define SDR6_READ_H

#include "bench.h"
#include <cfgmgr32.h>

struct reader_api {
    CONFIGRET (WINAPI *ids)(PCWSTR, PWCHAR, ULONG, ULONG);
    CONFIGRET (WINAPI *paths)(LPGUID, DEVINSTID_W, PWCHAR, ULONG, ULONG);
    CONFIGRET (WINAPI *locate)(PDEVINST, DEVINSTID_W, ULONG);
    CONFIGRET (WINAPI *node_id)(DEVINST, PWCHAR, ULONG, ULONG);
    CONFIGRET (WINAPI *property)(DEVINST, ULONG, PULONG, PVOID, PULONG, ULONG);
    HANDLE (WINAPI *open)(LPCWSTR, DWORD, DWORD, LPSECURITY_ATTRIBUTES, DWORD, DWORD, HANDLE);
    struct bench_api usb;
};

int cycle_once(int argc, wchar_t **argv, const struct reader_api *platform);
#endif
