/* SPDX-License-Identifier: GPL-3.0-or-later
 * Restricted librtlsdr for SDR6, adapted 2026-12-17. See NOTICE for revisions.
 * librtlsdr.c Copyright (C) 2012-2014 Steve Markgraf <steve@steve-m.de>
 *              Copyright (C) 2012 Dimitri Stolnikov <horiz0n@gmx.net>
 * tuner_r82xx.c Copyright (C) 2013 Mauro Carvalho Chehab <mchehab@redhat.com>
 *               Copyright (C) 2013 Steve Markgraf <steve@steve-m.de>
 * Originally GPL-2.0-or-later, without warranty.
 */
#include "fm.h"
#include <stddef.h>

#define COUNT(a) (sizeof(a) / sizeof((a)[0]))

/* Audited opening transfers 2..88 and a single family ID check. Each demodulator write has one sync IN.
 * The only two-byte demodulator write here is 00 00 at page 1 register 16. */
#define D(page, reg, length, first) \
    {0x40, ((reg) << 8) | 0x20, 0x0010 + (page), length, {first, 0}}, \
    {0xc0, 0x0120, 0x000a, 1, {0}}

static const struct {
    uint8_t type;
    uint16_t value, index, length;
    uint8_t data[2];
} setup[] = {
    {0x40, 0x2000, 0x0110, 1, {0x09}},
    {0x40, 0x2158, 0x0110, 2, {0x00, 0x02}},
    {0x40, 0x2148, 0x0110, 2, {0x10, 0x02}},
    {0x40, 0x300b, 0x0210, 1, {0x22}},
    {0x40, 0x3000, 0x0210, 1, {0xe8}},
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
    {0x40, 0x0034, 0x0610, 1, {0x00}},
    {0xc0, 0x0034, 0x0600, 1, {0}},
};
#undef D
_Static_assert(COUNT(setup) == 87, "SDR6 opening sequence");

static int prepare(const fm_io *io)
{
    for (size_t i = 0; i < COUNT(setup); ++i) {
        uint8_t bytes[] = {setup[i].data[0], setup[i].data[1]};
        if (io->control(io->ctx, setup[i].type, setup[i].value, setup[i].index,
                        bytes, setup[i].length))
            return -1;
        if (i == COUNT(setup) - 1 && bytes[0] != 0x69)
            return -1;
    }
    return 0;
}

static int demod(const fm_io *io, uint8_t reg, uint8_t first)
{
    uint8_t bytes[] = {first, 0};
    uint16_t length = reg == 0x9f || reg == 0xa1 ? 2 : 1;
    return io->control(io->ctx, 0x40, (uint16_t)(reg * 256 + 0x20),
                       reg == 8 ? 0x10 : 0x11, bytes, length) ||
           io->control(io->ctx, 0xc0, 0x0120, 0x000a, bytes, 1);
}

static int write_pair(const fm_io *io, uint8_t reg, uint8_t value)
{
    uint8_t pair[] = {reg, value};
    return io->control(io->ctx, 0x40, 0x34, 0x0610, pair, 2);
}

static int series(const fm_io *io, const uint8_t pairs[][2], size_t count)
{
    for (size_t i = 0; i < count; ++i)
        if (write_pair(io, pairs[i][0], pairs[i][1]))
            return -1;
    return 0;
}

/* Only tuner reads check raw R0. Demod sync has no specified value. */
static int status(const fm_io *io, uint8_t raw[5], uint16_t length)
{
    uint8_t pointer = 0;
    return io->control(io->ctx, 0x40, 0x34, 0x0610, &pointer, 1) ||
           io->control(io->ctx, 0xc0, 0x34, 0x0600, raw, length) ||
           raw[0] != 0x69;
}

/* R4[3:0] is the reversed high nibble of the wire byte. */
static uint8_t filter_code(uint8_t raw)
{
    return (uint8_t)(((raw & 0x80) >> 7) | ((raw & 0x40) >> 5) |
                     ((raw & 0x20) >> 3) | ((raw & 0x10) >> 1));
}

/* The 56 MHz calibration LO and all 206 FM LOs use mixer divisor 32.
   Both are on an integer kHz grid. Use the Blog integer SDM steps. */
static int pll(const fm_io *io, uint32_t lo_khz, uint8_t *r10, uint8_t r1a)
{
    uint8_t raw[5] = {0};
    uint32_t vco = lo_khz * 32;
    uint32_t whole = vco / 57600;
    uint32_t fraction = vco % 57600;
    if (whole < 13 || whole > 63 || fraction == 0)
        return -1;
    uint8_t n = (uint8_t)(((whole - 13) / 4) | (((whole - 13) % 4) << 6));
    uint32_t sdm = 0;
    for (unsigned d = 2; d <= 32768 && fraction > 1; d *= 2) {
        uint32_t step = 57600 / d;
        if (fraction > step) {
            sdm += 65536 / d;
            fraction -= step;
        }
    }

    /* R12[4:0] stays zero throughout this profile, including pw_sdm. */
    if (write_pair(io, 0x10, *r10) || write_pair(io, 0x1a, r1a) ||
        write_pair(io, 0x12, 0x80) || status(io, raw, 5))
        return -1;
    /* R4[5:4] after bit reversal, reference 2 for R820T. */
    unsigned fine = ((raw[4] & 4u) >> 1) | ((raw[4] & 8u) >> 3);
    uint8_t div = fine < 2 ? 0xa0 : fine == 2 ? 0x80 : 0x60;
    *r10 = (uint8_t)((*r10 & 0x1f) | div);
    if (write_pair(io, 0x10, *r10) || write_pair(io, 0x14, n) ||
        write_pair(io, 0x12, 0x80) ||
        write_pair(io, 0x16, (uint8_t)(sdm >> 8)) ||
        write_pair(io, 0x15, (uint8_t)sdm))
        return -1;

    for (unsigned attempt = 0; attempt < 2; ++attempt) {
        if (attempt && write_pair(io, 0x12, 0x60))
            return -1;
        io->sleep_ms(10);
        if (status(io, raw, 3))
            return -1;
        if (raw[2] & 0x02)
            return write_pair(io, 0x1a, (uint8_t)(r1a | 8));
    }
    return -1;
}

static int init_tuner(const fm_io *io, uint8_t *r10, uint8_t *code)
{
    uint8_t blocks[][8] = {
        {0x05,0x83,0x32,0x75,0xc0,0x40,0xd6,0x6c},
        {0x0c,0xf5,0x63,0x75,0x68,0x6c,0x83,0x80},
        {0x13,0x00,0x0f,0x00,0xc0,0x30,0x48,0xcc},
        {0x1a,0x60,0x00,0x54,0xae,0x4a,0xc0}
    };
    for (size_t i = 0; i < COUNT(blocks); ++i)
        if (io->control(io->ctx, 0x40, 0x34, 0x0610, blocks[i], i == 3 ? 7 : 8))
            return -1;

    uint8_t raw[5] = {0};
    *r10 = 0x6c;
    if (write_pair(io, 0x0c, 0xf0) || write_pair(io, 0x13, 0x31) ||
        write_pair(io, 0x1d, 0x86))
        return -1;
    for (unsigned attempt = 0; attempt < 2; ++attempt) {
        if (write_pair(io, 0x0b, 0x6c) || write_pair(io, 0x0f, 0x6c) ||
            write_pair(io, 0x10, *r10) || pll(io, 56000, r10, 0x60) ||
            write_pair(io, 0x0b, 0x7c))
            return -1;
        io->sleep_ms(1);
        if (write_pair(io, 0x0b, 0x6c) || write_pair(io, 0x0f, 0x68) ||
            status(io, raw, 5))
            return -1;
        *code = filter_code(raw[4]);
        if (*code != 0 && *code != 15)
            break;
    }
    if (*code == 0 || *code == 15)
        return -1;

    /* Fixed masks resolved against the exact successful prefix.
       R06=(32 & ~30)|10, R05 bit 7 set, R17 bits 5:4 both set. */
    uint8_t filter = (uint8_t)(0xd0 | *code);
    const uint8_t settings[][2] = {
        {0x0a,filter},{0x0b,0x6b},{0x07,0x75},{0x06,0x12},{0x1e,0x6a},
        {0x05,0x83},{0x1f,0x40},{0x0f,0x68},{0x19,0xec},
        {0x1d,0xc5},{0x1c,0x24},{0x0d,0x53},{0x0e,0x75},{0x05,0x83},
        {0x06,0x12},{0x11,0xbb},{0x17,0x30},{0x0a,filter},
        {0x1d,0xc5},{0x1c,0x20},{0x06,0x12},{0x1a,0x78},{0x1d,0xdd},
        {0x1c,0x24},{0x1e,0x6e},{0x1a,0x68}
    };
    return series(io, settings, COUNT(settings)) || demod(io, 1, 0x10);
}

static int sample_rate(const fm_io *io, uint8_t code)
{
    /* IF 2125 kHz, 240000 IQ/s, zero ppm. No nested tuning. */
    return demod(io, 1, 0x18) ||
           write_pair(io, 0x0a, (uint8_t)(0xc0 | code)) || write_pair(io, 0x0b, 0xe6) ||
           demod(io, 0x19, 0x3b) || demod(io, 0x1a, 0x47) || demod(io, 0x1b, 0x1d) ||
           demod(io, 1, 0x10) || demod(io, 0x9f, 0x0e) || demod(io, 0xa1, 0) ||
           demod(io, 0x3f, 0) || demod(io, 0x3e, 0) ||
           demod(io, 1, 0x14) || demod(io, 1, 0x10);
}

static int tune(const fm_io *io, uint8_t *r10, uint32_t khz)
{
    uint32_t lo = khz + 2125;
    uint8_t tf = lo < 90000 ? 0x44 : lo < 110000 ? 0x34 : 0x24;
    uint8_t hold[] = {0x10, 2}, run[] = {0, 0};
    *r10 &= 0xf4;
    return write_pair(io, 0x17, 0x30) || write_pair(io, 0x1a, 0x2a) ||
           write_pair(io, 0x1b, tf) || write_pair(io, 0x10, *r10) ||
           write_pair(io, 8, 0xc0) || write_pair(io, 9, 0x40) ||
           pll(io, lo, r10, 0x22) || demod(io, 1, 0x10) ||
           io->control(io->ctx, 0x40, 0x2148, 0x0110, hold, 2) ||
           io->control(io->ctx, 0x40, 0x2148, 0x0110, run, 2);
}

int fm_valid_khz(int khz)
{
    return khz >= 87500 && khz <= 108000 && khz % 100 == 0;
}

int fm_retune(const fm_io *io, uint8_t *r10, int khz)
{
    return !fm_valid_khz(khz) || demod(io, 1, 0x18) || tune(io, r10, khz);
}

int fm_start(const fm_io *io, uint8_t *r10, int khz)
{
    uint8_t code;
    return !fm_valid_khz(khz) || prepare(io) ||
           demod(io, 0xb1, 0x1a) || demod(io, 8, 0x4d) ||
           demod(io, 0x19, 0x38) || demod(io, 0x1a, 0x11) ||
           demod(io, 0x1b, 0x12) || demod(io, 0x15, 1) ||
           init_tuner(io, r10, &code) || sample_rate(io, code) ||
           demod(io, 1, 0x18) || write_pair(io, 5, 0x83) ||
           write_pair(io, 7, 0x75) || write_pair(io, 0x0c, 0x6b) ||
           tune(io, r10, khz);
}

int fm_stop(const fm_io *io)
{
    static const uint8_t standby[][2] = {
        {0x06,0xb1}, {0x05,0xa0}, {0x07,0x3a}, {0x08,0x40}, {0x09,0xc0},
        {0x0a,0x36}, {0x0c,0x35}, {0x0f,0x68}, {0x11,0x03}, {0x17,0xf4}, {0x19,0x0c}
    };
    uint8_t power = 0x20;
    return !io || !io->control ||
           demod(io, 1, 0x18) || series(io, standby, COUNT(standby)) ||
           demod(io, 1, 0x10) ||
           io->control(io->ctx, 0x40, 0x3000, 0x0210, &power, 1);
}
