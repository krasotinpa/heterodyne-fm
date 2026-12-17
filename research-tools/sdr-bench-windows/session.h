/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef SDR6_SESSION_H
#define SDR6_SESSION_H

#include "bench.h"

C_ASSERT(sizeof(WINUSB_SETUP_PACKET) == 8);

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
    if (api->step && packet.Request == 8 &&
        !api->step("GET_CONFIGURATION IN expected_setup=8008000000000100 expected_limit_ms=1000")) {
        if (!CloseHandle(io.hEvent)) r->event_error = last_error();
        return ERROR_WRITE_FAULT;
    }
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
    r->elapsed_us = api->now_us() - start;
    if (!error && r->elapsed_us >= budget_us) error = ERROR_TIMEOUT;
    if (!error && count != packet.Length) error = ERROR_BAD_LENGTH;
    r->count = count;
    if (!CloseHandle(io.hEvent)) {
        r->event_error = last_error();
        if (!error) error = r->event_error;
    }
    return error;
}

static DWORD open_and_read(const struct bench_api *api, HANDLE file, WINUSB_INTERFACE_HANDLE *usb,
                           struct bench_result *r)
{
    USB_INTERFACE_DESCRIPTOR iface = {0};
    WINUSB_PIPE_INFORMATION pipe = {0};
    WINUSB_SETUP_PACKET packet = {0x80, 8, 0, 0, 1};
    DWORD error;
    if (!api->admitted(file)) return ERROR_NOT_READY;
    if (api->step && !api->step("Initialize")) return ERROR_WRITE_FAULT;
    if (!api->initialize(file, usb)) {
        *usb = NULL;
        return last_error();
    }
    if (api->step && !api->step("QueryInterfaceSettings")) return ERROR_WRITE_FAULT;
    if (!api->interface_settings(*usb, 0, &iface)) return last_error();
    if (iface.bLength != sizeof(iface) || iface.bDescriptorType != USB_INTERFACE_DESCRIPTOR_TYPE ||
        iface.bInterfaceNumber != 0 || iface.bAlternateSetting != 0 || iface.bNumEndpoints != 1 ||
        iface.bInterfaceClass != 0xff || iface.bInterfaceSubClass != 0xff || iface.bInterfaceProtocol != 0xff)
        return ERROR_BAD_DEVICE;
    if (api->step && !api->step("QueryPipe")) return ERROR_WRITE_FAULT;
    if (!api->query_pipe(*usb, 0, 0, &pipe)) return last_error();
    if (pipe.PipeType != UsbdPipeTypeBulk || pipe.PipeId != 0x81 || pipe.MaximumPacketSize != 512)
        return ERROR_BAD_DEVICE;
    if (api->step && !api->step("map=IF0/alt0/ff-ff-ff/1/bulk-IN-81/512")) return ERROR_WRITE_FAULT;
    error = transfer(api, file, *usb, packet, &r->config, 1000, r);
    if (error) return error;
    return r->config == 1 ? ERROR_SUCCESS : ERROR_INVALID_DATA;
}

static void finish_session(const struct bench_api *api, HANDLE file, WINUSB_INTERFACE_HANDLE usb,
                           struct bench_result *r)
{
    if (!r->operation_error && !api->admitted(file)) r->operation_error = ERROR_NOT_READY;
    if (usb) {
        if (api->step) api->step("Free");
        if (!api->free_interface(usb)) r->free_error = last_error();
    }
    if (api->step) api->step("CloseHandle");
    if (!CloseHandle(file)) r->close_error = last_error();
}
#endif
