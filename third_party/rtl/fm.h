/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef SDR6_FM_H
#define SDR6_FM_H

#include <stdint.h>

typedef struct {
    void *ctx;
    /* Synchronous, request 00, 300 ms. Zero only for a complete transfer
       on the selected instance. No retries. */
    int (*control)(void *ctx, uint8_t type, uint16_t value, uint16_t index,
                   uint8_t *bytes, uint16_t length);
    void (*sleep_ms)(unsigned ms);
} fm_io;

/* A single owner must abort on the first failure, including a failed IQ read.
   Keep the last confirmed tuner register 10 across retunes. Zero means success. */
int fm_valid_khz(int khz);
int fm_start(const fm_io *io, uint8_t *r10, int khz);
int fm_retune(const fm_io *io, uint8_t *r10, int khz);
int fm_stop(const fm_io *io);

#endif
