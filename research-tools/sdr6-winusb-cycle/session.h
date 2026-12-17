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

enum { IQ_BYTES = 16384, IQ_BLOCKS = 480, IQ_LIMIT_US = 20000000 };
C_ASSERT(IQ_BYTES % 512 == 0);

static void encode(char *dst, const BYTE *data, ULONG length)
{
    static const char hex[] = "0123456789abcdef";
    for (ULONG i = 0; i < length; ++i) {
        *dst++ = hex[data[i] >> 4];
        *dst++ = hex[data[i] & 15];
    }
    *dst = 0;
}

/* A NULL setup means one bulk IN. Never submit two requests concurrently. */
static DWORD transfer(const struct bench_api *api, HANDLE file, WINUSB_INTERFACE_HANDLE usb,
                      const WINUSB_SETUP_PACKET *packet, BYTE *data, DWORD timeout, struct bench_result *r,
                      ULONGLONG iq_start)
{
    OVERLAPPED io = {0};
    ULONG count = 0;
    DWORD error = ERROR_SUCCESS;
    ULONGLONG start, elapsed;
    ULONGLONG budget_us = (ULONGLONG)timeout * 1000;
    const ULONG length = packet ? packet->Length : IQ_BYTES;
    const BOOL configuration = packet && packet->RequestType == 0x80;
    const BOOL input = packet && (configuration || packet->RequestType == 0xc0);
    const BOOL tuner = input && packet->Index == 0x0600;
    const char *name = !packet ? "iq" : configuration ? "GET_CONFIGURATION" :
                       tuner ? (length == 1 ? "tuner_id" : "status") : input ? "sync" :
                       packet->Value == 0x3000 && data[0] == 0x20 ? "shutdown" : "write";
    char setup[17], out[17] = "-", in[17] = "-";
    if (packet && (!length || length > 8)) return ERROR_BAD_LENGTH;
    if (!api->admitted(file)) return ERROR_NOT_READY;
    if (packet) {
        encode(setup, (const BYTE *)packet, 8);
        if (!input) encode(out, data, length);
    }
    io.hEvent = CreateEventW(NULL, TRUE, FALSE, NULL);
    if (!io.hEvent) return last_error();
    if (api->step && !(packet ?
        api->step("begin %s setup=%s out=%s limit_ms=%lu", name, setup, out, timeout) :
        api->step("begin iq pipe=81 bytes=%lu limit_ms=%lu", length, timeout))) {
        if (!CloseHandle(io.hEvent)) r->event_error = last_error();
        return ERROR_WRITE_FAULT;
    }
    start = api->now_us();
    if (!packet) {
        elapsed = start - iq_start;
        if (elapsed >= IQ_LIMIT_US) error = ERROR_TIMEOUT;
        else if (budget_us > IQ_LIMIT_US - elapsed) budget_us = IQ_LIMIT_US - elapsed;
    }
    if (!error && !(packet ? api->control(usb, *packet, data, length, &count, &io) :
                             api->read_pipe(usb, 0x81, data, length, &count, &io))) {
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
    if (!error && count != length) error = ERROR_BAD_LENGTH;
    if (input && count && count <= length) encode(in, data, count);
    if (!error && configuration && data[0] != 1) error = ERROR_INVALID_DATA;
    /* The R820T family ID is raw. Only status reads would reverse the bits. */
    if (!error && tuner && data[0] != 0x69) error = ERROR_INVALID_DATA;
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
    return transfer(api, file, *usb, &packet, &r->config, 1000, r, 0);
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
