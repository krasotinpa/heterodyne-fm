/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "session.h"
#include "fm.h"

/* Audited open steps 2..5 and a single family ID check. Each demodulator write has one sync IN.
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
    D(0, 0x06, 1, 0x80), D(1, 0xb1, 1, 0x1b), D(0, 0x0d, 1, 0x83),

    D(1, 0x01, 1, 0x18),
    {{0x40, 0, 0x0034, 0x0610, 1}, {0x00}},
    {{0xc0, 0, 0x0034, 0x0600, 1}, {0}},
};
#undef D
C_ASSERT(ARRAYSIZE(setup) == 87);

struct session {
    const struct bench_api *api;
    HANDLE file;
    WINUSB_INTERFACE_HANDLE usb;
    struct bench_result *result;
    unsigned controls;
    BOOL stopping;
};

static BOOL allowed(uint8_t type, uint16_t value, uint16_t index, const BYTE *data, uint16_t n, BOOL stopping)
{
    if (!data || !n || n > 8) return FALSE;
    if (type == 0xc0) {
        if (index == 0x000a) return value == 0x0120 && n == 1;
        return !stopping && index == 0x0600 && value == 0x0034 && (n == 3 || n == 5);
    }
    if (type != 0x40) return FALSE;
    if (index == 0x0610 && value == 0x0034) {
        if (n == 2) return data[0] >= 5 && data[0] <= 0x1f && data[0] != 0x18;
        if (stopping) return FALSE;
        return (n == 1 && data[0] == 0) || (n == 7 && data[0] == 0x1a) ||
               (n == 8 && (data[0] == 5 || data[0] == 0x0c || data[0] == 0x13));
    }
    if (index == 0x0011 && value == 0x0120 && n == 1)
        return data[0] == 0x10 || data[0] == 0x18 || (!stopping && data[0] == 0x14);
    if (stopping) return index == 0x0210 && value == 0x3000 && n == 1 && data[0] == 0x20;
    if (index == 0x0110) return value == 0x2148 && n == 2 &&
        ((!data[0] && !data[1]) || (data[0] == 0x10 && data[1] == 2));
    if (index == 0x0010) return value == 0x0820 && n == 1 && data[0] == 0x4d;
    if (index != 0x0011) return FALSE;
    if (n == 2) return !data[1] && ((value == 0x9f20 && data[0] == 0x0e) ||
                                   (value == 0xa120 && !data[0]));
    if (n != 1) return FALSE;
    switch (value) {
        case 0xb120: return data[0] == 0x1a;
        case 0x1920: return data[0] == 0x38 || data[0] == 0x3b;
        case 0x1a20: return data[0] == 0x11 || data[0] == 0x47;
        case 0x1b20: return data[0] == 0x12 || data[0] == 0x1d;
        case 0x1520: return data[0] == 1;
        case 0x3e20: case 0x3f20: return !data[0];
        default: return FALSE;
    }
}

static int fm_control(void *ctx, uint8_t type, uint16_t value, uint16_t index, uint8_t *bytes, uint16_t length)
{
    struct session *s = ctx;
    struct bench_result *r = s->result;
    const WINUSB_SETUP_PACKET packet = {type, 0, value, index, length};
    if (r->operation_error) return -1;
    if (++s->controls > (s->stopping ? 16u : 150u) || !allowed(type, value, index, bytes, length, s->stopping)) {
        r->operation_error = ERROR_INVALID_DATA;
        return -1;
    }
    r->operation_error = transfer(s->api, s->file, s->usb, &packet, bytes, 300, r, 0);
    return r->operation_error ? -1 : 0;
}

static DWORD capture(const struct session *s, HANDLE output)
{
    const struct bench_api *api = s->api;
    BYTE data[IQ_BYTES];
    DWORD error = 0, total = 0;
    ULONGLONG start = api->now_us();
    for (unsigned i = 0; i < IQ_BLOCKS; ++i) {
        DWORD written = 0;
        error = transfer(api, s->file, s->usb, NULL, data, 500, s->result, start);
        if (error) break;
        if (!api->write(output, data, IQ_BYTES, &written, NULL)) error = last_error();
        if (!error && written != IQ_BYTES) error = ERROR_WRITE_FAULT;
        total += written;
        if (!error && api->now_us() - start >= IQ_LIMIT_US) error = ERROR_TIMEOUT;
        if (error) break;
    }
    if (!error && total != IQ_BYTES * IQ_BLOCKS) error = ERROR_BAD_LENGTH;
    if (!error && !api->flush(output)) error = last_error();
    ULONGLONG elapsed = api->now_us() - start;
    if (!error && elapsed >= IQ_LIMIT_US) error = ERROR_TIMEOUT;
    if (api->step && !api->step("iq_file code=%lu bytes=%lu elapsed_us=%llu", error, total, elapsed) && !error)
        error = ERROR_WRITE_FAULT;
    return error;
}

struct bench_result run_cycle(const struct bench_api *api, HANDLE file)
{
    struct bench_result r = {0};
    WINUSB_INTERFACE_HANDLE usb = NULL;
    size_t i;
    if (!file || file == INVALID_HANDLE_VALUE) {
        r.operation_error = ERROR_INVALID_HANDLE;
        return r;
    }
    struct session session = {api, file, NULL, &r, 0, FALSE};
    const fm_io io = {&session, fm_control, api->sleep_ms};
    HANDLE output = api->create(L"fm903.cu8", GENERIC_WRITE, 0, NULL, CREATE_NEW, FILE_ATTRIBUTE_NORMAL, NULL);
    if (output == INVALID_HANDLE_VALUE) {
        r.operation_error = last_error();
        goto done;
    }
    if (api->step && !api->step("file=fm903.cu8 format=CU8 rate=240000 hz=90300000 blocks=480 size=16384 limit_ms=20000")) {
        r.operation_error = ERROR_WRITE_FAULT;
        goto done;
    }
    r.operation_error = open_and_read(api, file, &usb, &r);
    if (r.operation_error) goto done;
    for (i = 0; i < ARRAYSIZE(setup); ++i) {
        BYTE data[2] = {setup[i].data[0], setup[i].data[1]};
        r.operation_error = transfer(api, file, usb, &setup[i].packet, data, 300, &r, 0);
        if (r.operation_error) goto done;
    }
    session.usb = usb;
    if (fm_start(&io, 90300000) && !r.operation_error) r.operation_error = ERROR_INVALID_DATA;
    if (!r.operation_error) r.operation_error = capture(&session, output);
done:
    if (output != INVALID_HANDLE_VALUE) {
        DWORD closed = api->close_iq(output) ? ERROR_SUCCESS : last_error();
        if (!r.operation_error) r.operation_error = closed;
        if (api->step && !api->step("close_iq=%lu", closed) && !r.operation_error)
            r.operation_error = ERROR_WRITE_FAULT;
    }
    if (!r.operation_error) {
        session.stopping = TRUE;
        session.controls = 0;
        if (fm_stop(&io) && !r.operation_error) r.operation_error = ERROR_INVALID_DATA;
    }
    finish_session(api, file, usb, &r);
    return r;
}
