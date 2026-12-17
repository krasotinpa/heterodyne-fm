/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "session.h"

static const struct {
    WINUSB_SETUP_PACKET packet;
    BYTE data[2];
} setup[] = {
    {{0x40, 0, 0x2000, 0x0110, 1}, {0x09}},
    {{0x40, 0, 0x2158, 0x0110, 2}, {0x00, 0x02}},
    {{0x40, 0, 0x2148, 0x0110, 2}, {0x10, 0x02}},
    {{0x40, 0, 0x300b, 0x0210, 1}, {0x22}},
    {{0x40, 0, 0x3000, 0x0210, 1}, {0xe8}},
    {{0x40, 0, 0x0120, 0x0011, 1}, {0x14}},
    {{0xc0, 0, 0x0120, 0x000a, 1}, {0}},
    {{0x40, 0, 0x0120, 0x0011, 1}, {0x10}},
    {{0xc0, 0, 0x0120, 0x000a, 1}, {0}}
};

struct bench_result run_cycle(const struct bench_api *api, HANDLE file)
{
    struct bench_result r = {0};
    WINUSB_INTERFACE_HANDLE usb = NULL;
    size_t i;
    if (!file || file == INVALID_HANDLE_VALUE) {
        r.operation_error = ERROR_INVALID_HANDLE;
        return r;
    }
    r.operation_error = open_and_read(api, file, &usb, &r);
    if (r.operation_error) goto done;
    for (i = 0; i < ARRAYSIZE(setup); ++i) {
        BYTE data[2] = {setup[i].data[0], setup[i].data[1]};
        r.operation_error = transfer(api, file, usb, setup[i].packet, data, 300, &r);
        if (r.operation_error) goto done;
    }
    {
        BYTE off = 0x20;
        WINUSB_SETUP_PACKET out = {0x40, 0, 0x3000, 0x0210, 1};
        r.operation_error = transfer(api, file, usb, out, &off, 300, &r);
    }
done:
    finish_session(api, file, usb, &r);
    return r;
}
