/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef SDR6_FM_H
#define SDR6_FM_H

#include <stdint.h>

typedef struct {
    void *ctx;
    /* Synchronous, request 00, 300 ms. Zero only for a complete transfer
       on the selected instance, with logging. No retries. */
    int (*control)(void *ctx, uint8_t type, uint16_t value, uint16_t index,
                   uint8_t *bytes, uint16_t length);
    void (*sleep_ms)(unsigned ms);
} fm_io;

/* One owner. Start once immediately after raw ID 69, bridge on.
   Stop once only after successful start and completed IQ input.
   On any failure or disconnect the owner must forbid ALL further
   transfers in this session, including stop. Zero means success. */
int fm_start(const fm_io *io, uint32_t hz);
int fm_stop(const fm_io *io);

#endif
