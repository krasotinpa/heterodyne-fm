/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "session.h"

/* Audited open steps 3..5. Each demodulator write has one sync IN.
 * The only two-byte write here is 00 00 at page 1 register 16. */
#define D(page, reg, length, first) \
    {{0x40, 0, ((reg) << 8) | 0x20, 0x0010 + (page), length}, {first, 0}}, \
    {{0xc0, 0, 0x0120, 0x000a, 1}, {0}}

static const struct {
    WINUSB_SETUP_PACKET packet;
    BYTE data[2];
} setup[] = {
    {{0x40, 0, 0x2000, 0x0110, 1}, {0x09}},
    {{0x40, 0, 0x2158, 0x0110, 2}, {0x00, 0x02}},
    {{0x40, 0, 0x2148, 0x0110, 2}, {0x10, 0x02}},
    {{0x40, 0, 0x300b, 0x0210, 1}, {0x22}},
    {{0x40, 0, 0x3000, 0x0210, 1}, {0xe8}},
    D(1, 0x01, 1, 0x14), D(1, 0x01, 1, 0x10),
    D(1, 0x15, 1, 0x00), D(1, 0x16, 2, 0x00),
    D(1, 0x16, 1, 0x00), D(1, 0x17, 1, 0x00), D(1, 0x18, 1, 0x00),
    D(1, 0x19, 1, 0x00), D(1, 0x1a, 1, 0x00), D(1, 0x1b, 1, 0x00),

    D(1, 0x1c, 1, 0xca), D(1, 0x1d, 1, 0xdc), D(1, 0x1e, 1, 0xd7), D(1, 0x1f, 1, 0xd8),
    D(1, 0x20, 1, 0xe0), D(1, 0x21, 1, 0xf2), D(1, 0x22, 1, 0x0e), D(1, 0x23, 1, 0x35),
    D(1, 0x24, 1, 0x06), D(1, 0x25, 1, 0x50), D(1, 0x26, 1, 0x9c), D(1, 0x27, 1, 0x0d),
    D(1, 0x28, 1, 0x71), D(1, 0x29, 1, 0x11), D(1, 0x2a, 1, 0x14), D(1, 0x2b, 1, 0x71),
    D(1, 0x2c, 1, 0x74), D(1, 0x2d, 1, 0x19), D(1, 0x2e, 1, 0x41), D(1, 0x2f, 1, 0xa5),

    D(0, 0x19, 1, 0x05), D(1, 0x93, 1, 0xf0), D(1, 0x94, 1, 0x0f),
    D(1, 0x11, 1, 0x00), D(1, 0x04, 1, 0x00), D(0, 0x61, 1, 0x60),
    D(0, 0x06, 1, 0x80), D(1, 0xb1, 1, 0x1b), D(0, 0x0d, 1, 0x83)
};
#undef D
C_ASSERT(ARRAYSIZE(setup) == 83);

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
