/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "bench.h"

C_ASSERT(sizeof(WINUSB_SETUP_PACKET) == 8);

struct reg_write {
    USHORT address, index, length;
    BYTE data[2];
};

static const struct reg_write writes[] = {
    {0x2000, 0x0110, 1, {0x09}},
    {0x2158, 0x0110, 2, {0x00, 0x02}},
    {0x2148, 0x0110, 2, {0x10, 0x02}},
    {0x300b, 0x0210, 1, {0x22}},
    {0x3000, 0x0210, 1, {0xe8}}
};

static DWORD last_error(void)
{
    DWORD error = GetLastError();
    return error ? error : ERROR_GEN_FAILURE;
}

static DWORD transfer(const struct bench_api *api, HANDLE file, WINUSB_INTERFACE_HANDLE usb,
                      WINUSB_SETUP_PACKET packet, BYTE *data, DWORD timeout, struct bench_result *r)
{
    OVERLAPPED io = {0};
    ULONG count = 0;
    DWORD error = ERROR_SUCCESS;
    ULONGLONG start, elapsed;
    const ULONGLONG budget_us = (ULONGLONG)timeout * 1000;
    if (!api->admitted(file)) return ERROR_NOT_READY;
    io.hEvent = CreateEventW(NULL, TRUE, FALSE, NULL);
    if (!io.hEvent) return last_error();
    start = api->now_us();
    if (!api->control(usb, packet, data, packet.Length, &count, &io)) {
        error = last_error();
        if (error == ERROR_IO_PENDING) {
            DWORD wait_ms, state;
            elapsed = api->now_us() - start;
            wait_ms = elapsed >= budget_us ? 0 : (DWORD)((budget_us - elapsed + 999) / 1000);
            state = api->wait_event(io.hEvent, wait_ms);
            if (state == WAIT_OBJECT_0 && api->now_us() - start < budget_us) {
                error = api->complete(usb, &io, &count, TRUE) ? ERROR_SUCCESS : last_error();
            } else {
                error = state == WAIT_FAILED ? last_error() : ERROR_TIMEOUT;
                if (!api->cancel(file, &io)) r->cancel_error = last_error();
                /* Cancellation can race with normal completion. In both cases
                 * retain the event, request and data until this I/O is terminal. */
                WaitForSingleObject(io.hEvent, INFINITE);
                if (!api->complete(usb, &io, &count, TRUE)) r->drain_error = last_error();
            }
        }
    }
    if (!error && api->now_us() - start >= budget_us) error = ERROR_TIMEOUT;
    if (!error && count != packet.Length) error = ERROR_BAD_LENGTH;
    CloseHandle(io.hEvent);
    return error;
}

struct bench_result run_cycle(const struct bench_api *api, HANDLE file)
{
    struct bench_result r = {0};
    WINUSB_INTERFACE_HANDLE usb = NULL;
    USB_INTERFACE_DESCRIPTOR iface = {0};
    WINUSB_PIPE_INFORMATION pipe = {0};
    WINUSB_SETUP_PACKET packet = {0x80, 8, 0, 0, 1};
    BYTE config = 0;
    size_t i;
    if (!file || file == INVALID_HANDLE_VALUE) {
        r.operation_error = ERROR_INVALID_HANDLE;
        return r;
    }
    if (!api->admitted(file)) {
        r.operation_error = ERROR_NOT_READY;
        goto close_file;
    }
    if (!api->initialize(file, &usb)) {
        r.operation_error = last_error();
        goto close_file;
    }
    if (!api->interface_settings(usb, 0, &iface)) {
        r.operation_error = last_error();
        goto done;
    }
    if (iface.bLength != sizeof(iface) || iface.bDescriptorType != USB_INTERFACE_DESCRIPTOR_TYPE ||
        iface.bInterfaceNumber != 0 || iface.bAlternateSetting != 0 || iface.bNumEndpoints != 1 ||
        iface.bInterfaceClass != 0xff || iface.bInterfaceSubClass != 0xff || iface.bInterfaceProtocol != 0xff) {
        r.operation_error = ERROR_BAD_DEVICE;
        goto done;
    }
    if (!api->query_pipe(usb, 0, 0, &pipe)) {
        r.operation_error = last_error();
        goto done;
    }
    if (pipe.PipeType != UsbdPipeTypeBulk || pipe.PipeId != 0x81 || pipe.MaximumPacketSize != 512) {
        r.operation_error = ERROR_BAD_DEVICE;
        goto done;
    }
    r.operation_error = transfer(api, file, usb, packet, &config, 1000, &r);
    if (r.operation_error) goto done;
    if (config != 1) {
        r.operation_error = ERROR_INVALID_DATA;
        goto done;
    }
    for (i = 0; i < ARRAYSIZE(writes); ++i) {
        BYTE data[2] = {writes[i].data[0], writes[i].data[1]};
        WINUSB_SETUP_PACKET out = {0x40, 0, writes[i].address, writes[i].index, writes[i].length};
        r.operation_error = transfer(api, file, usb, out, data, 300, &r);
        if (r.operation_error) goto done;
    }
    {
        BYTE off = 0x20;
        WINUSB_SETUP_PACKET out = {0x40, 0, 0x3000, 0x0210, 1};
        r.operation_error = transfer(api, file, usb, out, &off, 300, &r);
    }
done:
    if (!r.operation_error && !api->admitted(file)) r.operation_error = ERROR_NOT_READY;
    if (!api->free_interface(usb)) r.free_error = last_error();
close_file:
    if (!CloseHandle(file)) r.close_error = last_error();
    return r;
}
