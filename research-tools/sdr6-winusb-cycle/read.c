/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "read.h"
#include <stdio.h>
#include <stdarg.h>

#define DEVICE_ID L"USB\\VID_0BDA&PID_2838&MI_00"
#define PREFIX DEVICE_ID L"\\"
static GUID interface_class = {0xc7d7c2c5,0x0e48,0x45eb,{0xa5,0xf1,0x8b,0x00,0x1e,0xad,0x35,0x30}};

/* This process has exactly one operator selection and opens exactly one file. */
static const struct reader_api *reader;
static const wchar_t *selection;
static WCHAR selected_path[512];

static BOOL log_line(const char *format, ...)
{
    SYSTEMTIME t;
    va_list args;
    GetSystemTime(&t);
    int prefix = printf("%04u-%02u-%02uT%02u:%02u:%02u.%03uZ t_us=%llu ", t.wYear, t.wMonth, t.wDay,
           t.wHour, t.wMinute, t.wSecond, t.wMilliseconds, reader->usb.now_us());
    va_start(args, format);
    int body = vprintf(format, args);
    va_end(args);
    return prefix >= 0 && body >= 0 && putchar('\n') != EOF && fflush(stdout) == 0 && !ferror(stdout);
}

/* Successful CM calls return double-NUL-terminated lists. Any overflow is a refusal. */
static BOOL single(const WCHAR *list) { return list[0] && !list[wcslen(list) + 1]; }

static BOOL resolve(WCHAR *path)
{
    WCHAR ids[MAX_DEVICE_ID_LEN + 1] = {0}, all[ARRAYSIZE(selected_path)] = {0}, service[32] = {0};
    ULONG bytes = sizeof(service), type = 0;
    DEVINST node;
    CONFIGRET rc = reader->ids(DEVICE_ID, ids, ARRAYSIZE(ids),
                              CM_GETIDLIST_FILTER_PRESENT | CM_GETIDLIST_FILTER_ENUMERATOR);
    /* Enumeration may lowercase the instance suffix. Require the exact PnP node ID. */
    if (rc || !single(ids) || _wcsicmp(selection, ids)) {
        log_line("STOP instance cm=%lu", rc);
        return FALSE;
    }
    rc = reader->locate(&node, ids, CM_LOCATE_DEVNODE_NORMAL);
    if (!rc) rc = reader->node_id(node, ids, ARRAYSIZE(ids), 0);
    if (rc || wcscmp(selection, ids)) {
        log_line("STOP instance cm=%lu", rc);
        return FALSE;
    }
    rc = reader->property(node, CM_DRP_SERVICE, &type, service, &bytes, 0);
    if (rc || type != REG_SZ || bytes != sizeof(L"WinUSB") || service[6] || _wcsicmp(service, L"WinUSB")) {
        log_line("STOP service cm=%lu", rc);
        return FALSE;
    }
    rc = reader->paths(&interface_class, NULL, all, ARRAYSIZE(all), CM_GET_DEVICE_INTERFACE_LIST_PRESENT);
    if (!rc) rc = reader->paths(&interface_class, ids, path, ARRAYSIZE(selected_path),
                               CM_GET_DEVICE_INTERFACE_LIST_PRESENT);
    if (rc || !single(all) || !single(path) || wcscmp(path, all)) {
        log_line("STOP interface cm=%lu", rc);
        return FALSE;
    }
    return TRUE;
}

static BOOL admitted(HANDLE file)
{
    WCHAR current[ARRAYSIZE(selected_path)] = {0};
    if (!file || !resolve(current)) return FALSE;
    if (!wcscmp(current, selected_path)) return TRUE;
    log_line("STOP changed path");
    return FALSE;
}

int cycle_once(int argc, wchar_t **argv, const struct reader_api *platform)
{
    struct bench_api api = platform->usb;
    struct bench_result r;
    HANDLE file;
    if (argc != 3 || wcscmp(argv[1], L"--baseband-once") ||
        wcsncmp(argv[2], PREFIX, ARRAYSIZE(PREFIX) - 1) || !argv[2][ARRAYSIZE(PREFIX) - 1]) {
        puts("STOP expected --baseband-once and full MI_00 instance ID");
        return 2;
    }
    reader = platform;
    selection = argv[2];
    api.admitted = admitted;
    if (!api.step) api.step = log_line;
    if (!api.step("resolve MI_00") || !resolve(selected_path) || !api.step("CreateFileW exclusive")) return 1;
    ULONGLONG start = api.now_us();
    file = reader->open(selected_path, GENERIC_READ | GENERIC_WRITE, 0, NULL,
                       OPEN_EXISTING, FILE_FLAG_OVERLAPPED, NULL);
    DWORD error = file == INVALID_HANDLE_VALUE ? GetLastError() : 0;
    BOOL logged = api.step("open=%lu elapsed_us=%llu", error, api.now_us() - start);
    if (file == INVALID_HANDLE_VALUE) return 1;
    if (!logged) {
        if (!CloseHandle(file)) log_line("STOP close=%lu", GetLastError());
        return 1;
    }
    r = run_cycle(&api, file);
    if (!api.step("session=%lu free=%lu close=%lu", r.operation_error, r.free_error, r.close_error) ||
        r.operation_error || r.free_error || r.close_error) return 1;
    return api.step("PASS application only; USB trace required") ? 0 : 1;
}
