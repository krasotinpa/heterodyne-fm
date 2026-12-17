/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "session.h"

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
    finish_session(api, file, usb, &r);
    return r;
}
