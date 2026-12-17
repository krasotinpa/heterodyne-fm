/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "read.h"
#include <stdio.h>
#include <stdlib.h>

#define CHECK(condition) do { if (!(condition)) { \
    fprintf(stderr, "FAIL line %d: %s\n", __LINE__, #condition); exit(1); \
} } while (0)

#define MI L"USB\\VID_0BDA&PID_2838&MI_00"
#define ID MI L"\\7&1234&0&0000"
#define PATH_A L"fake-symbolic-link"

enum scenario {
    OK, MISSING, OTHER_ID, TWO_IDS, LIST_ERROR, NO_LINK, TWO_LINKS, WRONG_LINK, NO_SERVICE, WRONG_SERVICE,
    BUSY, CHANGED_AFTER_OPEN, INIT_FAILED, WRONG_INTERFACE, WRONG_PIPE, CHANGED_BEFORE_IN,
    FAIL_READ, EMPTY_READ, BAD_CONFIG, LIMIT, PENDING, TIMEOUT, CHANGED_AFTER_IN, FREE_FAILED
};

static struct {
    enum scenario test;
    int scans, opens, initialized, queried, pipes, packets, freed, cancels, completed;
    HANDLE file;
    ULONGLONG us;
} model;

static CONFIGRET WINAPI ids(PCWSTR filter, PWCHAR buffer, ULONG length, ULONG flags)
{
    const WCHAR many[] = ID L"\0" MI L"\\OTHER\0";
    CHECK(!wcscmp(filter, MI) && flags == (CM_GETIDLIST_FILTER_PRESENT | CM_GETIDLIST_FILTER_ENUMERATOR));
    CHECK(length >= ARRAYSIZE(many));
    ++model.scans;
    if (model.test == LIST_ERROR) return CR_BUFFER_SMALL;
    if (model.test == TWO_IDS) memcpy(buffer, many, sizeof(many));
    else if (model.test == MISSING) buffer[0] = 0;
    else {
        const WCHAR *id = model.test == OTHER_ID ? MI L"\\OTHER" : ID;
        memcpy(buffer, id, (wcslen(id) + 1) * sizeof(*buffer));
        buffer[wcslen(id) + 1] = 0;
    }
    return CR_SUCCESS;
}

static CONFIGRET WINAPI paths(LPGUID guid, DEVINSTID_W id, PWCHAR buffer, ULONG length, ULONG flags)
{
    const GUID expected = {0xc7d7c2c5,0x0e48,0x45eb,{0xa5,0xf1,0x8b,0x00,0x1e,0xad,0x35,0x30}};
    const WCHAR many[] = PATH_A L"\0other-path\0";
    CHECK(!memcmp(guid, &expected, sizeof(expected)) && (!id || !wcscmp(id, ID)));
    CHECK(flags == CM_GET_DEVICE_INTERFACE_LIST_PRESENT && length >= ARRAYSIZE(many));
    if (model.test == NO_LINK) buffer[0] = 0;
    else if (model.test == TWO_LINKS && !id) memcpy(buffer, many, sizeof(many));
    else {
        BOOL changed = (model.test == WRONG_LINK && !id) ||
                       (model.test == CHANGED_AFTER_OPEN && model.opens) ||
                       (model.test == CHANGED_BEFORE_IN && model.pipes) ||
                       (model.test == CHANGED_AFTER_IN && model.packets);
        if (changed) memcpy(buffer, L"new-path", sizeof(L"new-path"));
        else memcpy(buffer, PATH_A, sizeof(PATH_A));
        buffer[wcslen(buffer) + 1] = 0;
    }
    return CR_SUCCESS;
}

static CONFIGRET WINAPI locate(PDEVINST node, DEVINSTID_W id, ULONG flags)
{
    CHECK(!wcscmp(id, ID) && flags == CM_LOCATE_DEVNODE_NORMAL);
    *node = 42;
    return CR_SUCCESS;
}

static CONFIGRET WINAPI property(DEVINST node, ULONG key, PULONG type, PVOID data, PULONG bytes, ULONG flags)
{
    CHECK(node == 42 && key == CM_DRP_SERVICE && !flags && *bytes >= sizeof(L"WinUSB"));
    if (model.test == NO_SERVICE) return CR_NO_SUCH_VALUE;
    *type = REG_SZ;
    memcpy(data, L"WinUSB", sizeof(L"WinUSB"));
    if (model.test == WRONG_SERVICE) memcpy(data, L"Other!", sizeof(L"Other!"));
    *bytes = sizeof(L"WinUSB");
    return CR_SUCCESS;
}

static HANDLE WINAPI open_file(LPCWSTR path, DWORD access, DWORD share, LPSECURITY_ATTRIBUTES security,
                               DWORD mode, DWORD flags, HANDLE template_file)
{
    CHECK(++model.opens == 1 && model.scans && !wcscmp(path, PATH_A));
    CHECK(access == (GENERIC_READ | GENERIC_WRITE) && !share && !security);
    CHECK(mode == OPEN_EXISTING && flags == FILE_FLAG_OVERLAPPED && !template_file);
    if (model.test == BUSY) { SetLastError(ERROR_SHARING_VIOLATION); return INVALID_HANDLE_VALUE; }
    model.file = CreateEventW(NULL, TRUE, FALSE, NULL);
    CHECK(model.file);
    return model.file;
}

static BOOL WINAPI init(HANDLE file, PWINUSB_INTERFACE_HANDLE usb)
{
    CHECK(file == model.file && ++model.initialized == 1);
    if (model.test == INIT_FAILED) { SetLastError(ERROR_ACCESS_DENIED); return FALSE; }
    *usb = &model;
    return TRUE;
}

static BOOL WINAPI query(WINUSB_INTERFACE_HANDLE usb, UCHAR alt, PUSB_INTERFACE_DESCRIPTOR desc)
{
    USB_INTERFACE_DESCRIPTOR map = {9, 4, 0, 0, 1, 0xff, 0xff, 0xff, 5};
    CHECK(usb == &model && !alt && ++model.queried == 1);
    *desc = map;
    if (model.test == WRONG_INTERFACE) desc->bInterfaceNumber = 1;
    return TRUE;
}

static BOOL WINAPI pipe_info(WINUSB_INTERFACE_HANDLE usb, UCHAR alt, UCHAR index, PWINUSB_PIPE_INFORMATION pipe)
{
    CHECK(usb == &model && !alt && !index && model.queried && ++model.pipes == 1);
    pipe->PipeType = UsbdPipeTypeBulk;
    pipe->PipeId = model.test == WRONG_PIPE ? 0x82 : 0x81;
    pipe->MaximumPacketSize = 512;
    return TRUE;
}

static BOOL WINAPI control(WINUSB_INTERFACE_HANDLE usb, WINUSB_SETUP_PACKET packet,
                           PUCHAR data, ULONG length, PULONG count, LPOVERLAPPED io)
{
    const BYTE expected[] = {0x80, 8, 0, 0, 0, 0, 1, 0};
    CHECK(usb == &model && model.pipes && !model.freed && ++model.packets == 1);
    CHECK(!memcmp(&packet, expected, sizeof(expected)) && length == 1 && io && io->hEvent);
    if (model.test == FAIL_READ) { SetLastError(ERROR_GEN_FAILURE); return FALSE; }
    *data = model.test == BAD_CONFIG ? 2 : 1;
    if (model.test == LIMIT) model.us = 1000000;
    if (model.test == PENDING || model.test == TIMEOUT) {
        if (model.test == PENDING) CHECK(SetEvent(io->hEvent));
        SetLastError(ERROR_IO_PENDING);
        return FALSE;
    }
    *count = model.test == EMPTY_READ ? 0 : 1;
    return TRUE;
}

static BOOL WINAPI cancel(HANDLE file, LPOVERLAPPED io)
{
    CHECK(file == model.file && model.test == TIMEOUT && ++model.cancels == 1);
    return SetEvent(io->hEvent);
}

static DWORD WINAPI wait_event(HANDLE event, DWORD ms)
{
    CHECK(ms == 1000);
    return WaitForSingleObject(event, 0);
}

static BOOL WINAPI complete(WINUSB_INTERFACE_HANDLE usb, LPOVERLAPPED io, PULONG n, BOOL wait)
{
    CHECK(usb == &model && wait && ++model.completed == 1);
    CHECK(WaitForSingleObject(io->hEvent, 0) == WAIT_OBJECT_0);
    *n = 1; /* Late success must not erase the timeout. */
    return TRUE;
}

static BOOL WINAPI release(WINUSB_INTERFACE_HANDLE usb)
{
    CHECK(usb == &model && ++model.freed == 1);
    if (model.test == FREE_FAILED) { SetLastError(ERROR_BUSY); return FALSE; }
    return TRUE;
}

static ULONGLONG WINAPI now(void) { return model.us; }

static const struct reader_api reader = {
    ids, paths, locate, property, open_file,
    {init, query, pipe_info, control, complete, release, cancel, now, wait_event, NULL, NULL}
};

int main(void)
{
    wchar_t *args[] = {L"reader", L"--read-once", ID, L"extra"};
    CHECK(read_once(1, args, &reader) == 2 && read_once(2, args, &reader) == 2 && read_once(4, args, &reader) == 2);
    args[1] = L"--other";
    CHECK(read_once(3, args, &reader) == 2);
    args[1] = L"--read-once";
    args[2] = L"USB\\VID_0BDA&PID_2838&MI_01\\7&1234&0&0000";
    CHECK(read_once(3, args, &reader) == 2 && !model.scans && !model.opens);
    args[2] = ID;
    for (int i = OK; i <= FREE_FAILED; ++i) {
        DWORD flags;
        memset(&model, 0, sizeof(model));
        model.test = (enum scenario)i;
        printf("FAKE scenario=%d\n", i);
        CHECK(read_once(3, args, &reader) == ((i == OK || i == PENDING) ? 0 : 1));
        CHECK(model.opens == (i == OK || i >= BUSY));
        CHECK(model.initialized == (i == OK || i >= INIT_FAILED));
        CHECK(model.packets == (i == OK || i >= FAIL_READ));
        CHECK(model.freed == (i == OK || i >= WRONG_INTERFACE));
        CHECK(model.cancels == (i == TIMEOUT));
        CHECK(model.completed == (i == TIMEOUT || i == PENDING));
        CHECK(!model.file || (!GetHandleInformation(model.file, &flags) && GetLastError() == ERROR_INVALID_HANDLE));
    }
    printf("PASS %d read scenarios on fake Windows APIs plus CLI guards\n", FREE_FAILED + 1);
    return 0;
}
