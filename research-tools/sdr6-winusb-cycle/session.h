/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef SDR6_SESSION_H
#define SDR6_SESSION_H

#include "bench.h"
#include <stdio.h>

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
    const BYTE *setup = (const BYTE *)&packet;
    const BOOL configuration = packet.RequestType == 0x80;
    const BOOL input = configuration || packet.RequestType == 0xc0;
    const char *name = configuration ? "GET_CONFIGURATION" : input ? "sync" :
                       data[0] == 0x20 ? "shutdown" : "write";
    char out[5] = "-", in[3] = "-";
    if (!api->admitted(file)) return ERROR_NOT_READY;
    if (!input) {
        if (packet.Length == 1) snprintf(out, sizeof(out), "%02x", data[0]);
        else snprintf(out, sizeof(out), "%02x%02x", data[0], data[1]);
    }
    io.hEvent = CreateEventW(NULL, TRUE, FALSE, NULL);
    if (!io.hEvent) return last_error();
    if (api->step && !api->step("begin %s setup=%02x%02x%02x%02x%02x%02x%02x%02x out=%s limit_ms=%lu",
                              name, setup[0], setup[1], setup[2], setup[3], setup[4], setup[5], setup[6], setup[7],
                              out, timeout)) {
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
                if (api->step) api->step("cancel_pending reason=%lu cancel=%lu", error, r->cancel_error);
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
    if (input && count == 1) snprintf(in, sizeof(in), "%02x", data[0]);
    if (!error && configuration && data[0] != 1) error = ERROR_INVALID_DATA;
    r->count = count;
    if (!CloseHandle(io.hEvent)) {
        r->event_error = last_error();
        if (!error) error = r->event_error;
    }
    if (api->step && !api->step("end %s operation=%lu elapsed_us=%llu count=%lu in=%s cancel=%lu drain=%lu event_close=%lu",
                               name, error, r->elapsed_us, count, in, r->cancel_error, r->drain_error, r->event_error)
        && !error) error = ERROR_WRITE_FAULT;
    return error;
}

static BOOL log_api(const struct bench_api *api, const char *name, DWORD error, ULONGLONG start)
{
    return !api->step || api->step("%s code=%lu elapsed_us=%llu", name, error, api->now_us() - start);
}

static DWORD open_and_read(const struct bench_api *api, HANDLE file, WINUSB_INTERFACE_HANDLE *usb,
                           struct bench_result *r)
{
    USB_INTERFACE_DESCRIPTOR iface = {0};
    WINUSB_PIPE_INFORMATION pipe = {0};
    WINUSB_SETUP_PACKET packet = {0x80, 8, 0, 0, 1};
    if (!api->admitted(file)) return ERROR_NOT_READY;
    ULONGLONG start = api->now_us();
    DWORD error = api->initialize(file, usb) ? ERROR_SUCCESS : last_error();
    if (error) *usb = NULL;
    if (!log_api(api, "Initialize", error, start) && !error) return ERROR_WRITE_FAULT;
    if (error) return error;
    start = api->now_us();
    error = api->interface_settings(*usb, 0, &iface) ? ERROR_SUCCESS : last_error();
    if (!error && (iface.bLength != sizeof(iface) || iface.bDescriptorType != USB_INTERFACE_DESCRIPTOR_TYPE ||
        iface.bInterfaceNumber != 0 || iface.bAlternateSetting != 0 || iface.bNumEndpoints != 1 ||
        iface.bInterfaceClass != 0xff || iface.bInterfaceSubClass != 0xff || iface.bInterfaceProtocol != 0xff))
        error = ERROR_BAD_DEVICE;
    if (!log_api(api, "QueryInterfaceSettings", error, start) && !error) return ERROR_WRITE_FAULT;
    if (error) return error;
    start = api->now_us();
    error = api->query_pipe(*usb, 0, 0, &pipe) ? ERROR_SUCCESS : last_error();
    if (!error && (pipe.PipeType != UsbdPipeTypeBulk || pipe.PipeId != 0x81 || pipe.MaximumPacketSize != 512))
        error = ERROR_BAD_DEVICE;
    if (!log_api(api, "QueryPipe", error, start) && !error) return ERROR_WRITE_FAULT;
    if (error) return error;
    if (api->step && !api->step("map=IF0/alt0/ff-ff-ff/1/bulk-IN-81/512")) return ERROR_WRITE_FAULT;
    return transfer(api, file, *usb, packet, &r->config, 1000, r);
}

static void finish_session(const struct bench_api *api, HANDLE file, WINUSB_INTERFACE_HANDLE usb,
                           struct bench_result *r)
{
    if (!r->operation_error && !api->admitted(file)) r->operation_error = ERROR_NOT_READY;
    if (usb) {
        ULONGLONG start = api->now_us();
        if (!api->free_interface(usb)) r->free_error = last_error();
        if (!log_api(api, "Free", r->free_error, start)
            && !r->operation_error) r->operation_error = ERROR_WRITE_FAULT;
    }
    ULONGLONG start = api->now_us();
    if (!CloseHandle(file)) r->close_error = last_error();
    if (!log_api(api, "CloseHandle", r->close_error, start)
        && !r->operation_error) r->operation_error = ERROR_WRITE_FAULT;
}
#endif
