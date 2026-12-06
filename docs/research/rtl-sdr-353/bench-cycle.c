/* SPDX-License-Identifier: GPL-3.0-or-later */
/* Offline experiment for #353. Build with the audited librtlsdr source and
 * the libusb header. The executable defines its own USB functions. */
#include <assert.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "librtlsdr.c"

#ifdef NDEBUG
#error "The bench checks require assertions."
#endif

enum fault { NO_FAULT, IO_ERROR, SHORT_REPLY };

struct fake_bus {
    int calls;
    int claims;
    int releases;
    int fault_at;
    enum fault fault;
    uint8_t configuration;
    bool busy;
    bool release_error;
};

static struct fake_bus bus;
static int handle_marker;

struct packet {
    uint8_t type, request;
    uint16_t value, index, length;
    uint8_t bytes[2];
    unsigned timeout_ms;
};

/* Expected packets from the owner's bench decision, in wire order. */
static const struct packet expected[] = {
    {0x80, 0x08, 0,      0,      1, {0},          1000},
    {0x40, 0x00, 0x2000, 0x0110, 1, {0x09},        300},
    {0x40, 0x00, 0x2158, 0x0110, 2, {0x00, 0x02},  300},
    {0x40, 0x00, 0x2148, 0x0110, 2, {0x10, 0x02},  300},
    {0x40, 0x00, 0x300b, 0x0210, 1, {0x22},        300},
    {0x40, 0x00, 0x3000, 0x0210, 1, {0xe8},        300},
    {0x40, 0x00, 0x3000, 0x0210, 1, {0x20},        300}
};

int libusb_control_transfer(libusb_device_handle *handle, uint8_t type,
        uint8_t request, uint16_t value, uint16_t index, unsigned char *data,
        uint16_t length, unsigned timeout_ms)
{
    assert(handle == (libusb_device_handle *)&handle_marker);
    assert((size_t)bus.calls < sizeof(expected) / sizeof(expected[0]));
    const struct packet *p = &expected[bus.calls++];
    assert(p->type == type && p->request == request);
    assert(p->value == value && p->index == index);
    assert(p->length == length && p->timeout_ms == timeout_ms);
    if (type == 0x40) {
        assert(bus.claims == 1 && bus.releases == 0);
        assert(memcmp(data, p->bytes, length) == 0);
    } else {
        assert(bus.claims == 0);
        *data = bus.configuration;
    }
    if (bus.calls == bus.fault_at) {
        if (bus.fault == IO_ERROR) return LIBUSB_ERROR_IO;
        if (bus.fault == SHORT_REPLY) return length - 1;
    }
    return length;
}

int libusb_claim_interface(libusb_device_handle *handle, int interface_number)
{
    assert(handle == (libusb_device_handle *)&handle_marker);
    assert(interface_number == 0 && bus.claims == 0 && bus.calls == 1);
    ++bus.claims;
    return bus.busy ? LIBUSB_ERROR_BUSY : 0;
}

int libusb_release_interface(libusb_device_handle *handle, int interface_number)
{
    assert(handle == (libusb_device_handle *)&handle_marker);
    assert(interface_number == 0 && bus.claims == 1 && !bus.busy);
    assert(bus.releases == 0);
    ++bus.releases;
    return bus.release_error ? LIBUSB_ERROR_IO : 0;
}

struct outcome {
    int operation;
    int release;
};

/* The caller supplies the identity of this session, including at shutdown. */
struct session {
    bool manually_selected;
    bool permitted;
    bool same_at_shutdown;
    bool tuner_started_at_shutdown;
};

static struct outcome run_cycle(rtlsdr_dev_t *device, struct session session)
{
    static const struct {
        uint8_t block;
        uint16_t address, value;
        uint8_t length;
    } setup[] = {
        {USBB, USB_SYSCTL,     0x09,   1},
        {USBB, USB_EPA_MAXPKT, 0x0002, 2},
        {USBB, USB_EPA_CTL,    0x1002, 2},
        {SYSB, DEMOD_CTL_1,    0x22,   1},
        {SYSB, DEMOD_CTL,      0xe8,   1}
    };
    struct outcome result = {0};
    if (!session.manually_selected || !session.permitted) {
        result.operation = LIBUSB_ERROR_ACCESS;
        return result;
    }
    uint8_t configuration = 0;
    int count = libusb_control_transfer(device->devh, 0x80, 8, 0, 0, &configuration, 1, 1000);
    if (count != 1 || configuration != 1) {
        result.operation = count < 0 ? count : LIBUSB_ERROR_IO;
        return result;
    }
    result.operation = libusb_claim_interface(device->devh, 0);
    if (result.operation < 0) return result;

    for (size_t i = 0; i < sizeof(setup) / sizeof(setup[0]); ++i) {
        count = rtlsdr_write_reg(device, setup[i].block, setup[i].address,
                                 setup[i].value, setup[i].length);
        if (count != setup[i].length) {
            result.operation = count < 0 ? count : LIBUSB_ERROR_IO;
            break;
        }
    }
    if (result.operation == 0 && !session.same_at_shutdown) {
        result.operation = LIBUSB_ERROR_NO_DEVICE;
    }
    if (result.operation == 0 && session.tuner_started_at_shutdown) {
        result.operation = LIBUSB_ERROR_BUSY;
    }
    if (result.operation == 0) {
        count = rtlsdr_write_reg(device, SYSB, DEMOD_CTL, 0x20, 1);
        if (count != 1) result.operation = count < 0 ? count : LIBUSB_ERROR_IO;
    }
    result.release = libusb_release_interface(device->devh, 0);
    return result;
}

int main(void)
{
    rtlsdr_dev_t device = {.devh = (libusb_device_handle *)&handle_marker};
    struct session session = {true, true, true, false};
    bus = (struct fake_bus){.configuration = 1};
    struct outcome result = run_cycle(&device, session);
    assert(result.operation == 0 && result.release == 0);
    assert(bus.calls == 7 && bus.claims == 1 && bus.releases == 1);
    puts("Nominal cycle: 1 configuration read, 5 setup writes, 1 shutdown write, 1 claim/release");

    for (int step = 1; step <= 7; ++step) {
        for (enum fault fault = IO_ERROR; fault <= SHORT_REPLY; ++fault) {
            bus = (struct fake_bus){.configuration = 1, .fault_at = step, .fault = fault};
            result = run_cycle(&device, session);
            assert(result.operation < 0 && result.release == 0);
            assert(bus.calls == step);
            assert(bus.claims == (step != 1) && bus.releases == bus.claims);
        }
    }
    puts("14 injected transfer failures: first fault stops all further control transfers");

    bus = (struct fake_bus){.configuration = 2};
    result = run_cycle(&device, session);
    assert(result.operation < 0 && bus.calls == 1 && bus.claims == 0 && bus.releases == 0);

    bus = (struct fake_bus){.configuration = 1, .busy = true};
    result = run_cycle(&device, session);
    assert(result.operation == LIBUSB_ERROR_BUSY && bus.calls == 1);
    assert(bus.claims == 1 && bus.releases == 0);

    bus = (struct fake_bus){.configuration = 1, .release_error = true};
    result = run_cycle(&device, session);
    assert(result.operation == 0 && result.release < 0 && bus.calls == 7);
    assert(bus.claims == 1 && bus.releases == 1);
    puts("Wrong configuration, busy interface and failed release checked");

    for (unsigned i = 0; i < 4; ++i) {
        struct session denied = session;
        if (i == 0) denied.manually_selected = false;
        if (i == 1) denied.permitted = false;
        if (i == 2) denied.same_at_shutdown = false;
        if (i == 3) denied.tuner_started_at_shutdown = true;
        bus = (struct fake_bus){.configuration = 1};
        result = run_cycle(&device, denied);
        assert(result.operation < 0);
        const int expected_calls = i < 2 ? 0 : 6;
        assert(bus.calls == expected_calls);
        assert(bus.claims == (expected_calls != 0) && bus.releases == bus.claims);
    }
    puts("Admission denied or shutdown guard changed: no out-of-scope writes");
    return 0;
}
