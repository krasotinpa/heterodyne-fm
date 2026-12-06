/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "bench.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define CHECK(condition) do { if (!(condition)) { \
    fprintf(stderr, "FAIL line %d: %s\n", __LINE__, #condition); exit(1); \
} } while (0)

/* Independent oracle: bytes from the owner's Android bench decision. */
static const BYTE expected_setup[][8] = {
    {0x80, 8, 0, 0, 0, 0, 1, 0},
    {0x40, 0, 0x00, 0x20, 0x10, 1, 1, 0},
    {0x40, 0, 0x58, 0x21, 0x10, 1, 2, 0},
    {0x40, 0, 0x48, 0x21, 0x10, 1, 2, 0},
    {0x40, 0, 0x0b, 0x30, 0x10, 2, 1, 0},
    {0x40, 0, 0x00, 0x30, 0x10, 2, 1, 0},
    {0x40, 0, 0x00, 0x30, 0x10, 2, 1, 0}
};
static const BYTE expected_data[][2] = {{0}, {9}, {0, 2}, {0x10, 2}, {0x22}, {0xe8}, {0x20}};

enum model_fault {
    NORMAL, FAIL_SUBMIT, SHORT_REPLY, PENDING_OK, PENDING_SHORT, FAIL_COMPLETE,
    TIMEOUT_CANCEL, TIMEOUT_RACE, TIMEOUT_CANCEL_DENIED
};

enum condition {
    GOOD, INIT_ERROR, QUERY_ERROR, PIPE_ERROR, WRONG_INTERFACE, WRONG_ALT, WRONG_CLASS,
    EXTRA_ENDPOINT, WRONG_PIPE, WRONG_TYPE, WRONG_PACKET, STALE, TUNER_STARTED, FREE_ERROR
};

static struct {
    HANDLE file;
    int initialized, queried, pipes, packets, freed;
    BYTE configuration;
    int fault_at;
    enum model_fault fault;
    int cancels, completions;
    HANDLE events[7];
    LPOVERLAPPED pending;
    HANDLE late_worker;
    ULONG pending_length;
    enum condition condition;
    int change_after;
    BOOL trace;
    ULONGLONG clock_us;
    DWORD submit_us;
    int cost_at_step;
} model;

static BOOL WINAPI init(HANDLE file, PWINUSB_INTERFACE_HANDLE handle)
{
    CHECK(file == model.file && ++model.initialized == 1);
    if (model.condition == INIT_ERROR) { SetLastError(ERROR_ACCESS_DENIED); return FALSE; }
    *handle = &model;
    return TRUE;
}

static BOOL WINAPI query(WINUSB_INTERFACE_HANDLE handle, UCHAR alt, PUSB_INTERFACE_DESCRIPTOR desc)
{
    CHECK(handle == &model && alt == 0 && ++model.queried == 1);
    memset(desc, 0, sizeof(*desc));
    desc->bLength = (UCHAR)sizeof(*desc);
    desc->bDescriptorType = USB_INTERFACE_DESCRIPTOR_TYPE;
    desc->bNumEndpoints = 1;
    desc->bInterfaceClass = desc->bInterfaceSubClass = desc->bInterfaceProtocol = 0xff;
    if (model.condition == QUERY_ERROR) { SetLastError(ERROR_GEN_FAILURE); return FALSE; }
    if (model.condition == WRONG_INTERFACE) desc->bInterfaceNumber = 1;
    if (model.condition == WRONG_ALT) desc->bAlternateSetting = 1;
    if (model.condition == WRONG_CLASS) desc->bInterfaceClass = 3;
    if (model.condition == EXTRA_ENDPOINT) desc->bNumEndpoints = 2;
    return TRUE;
}

static BOOL WINAPI pipe_info(WINUSB_INTERFACE_HANDLE handle, UCHAR alt, UCHAR index, PWINUSB_PIPE_INFORMATION pipe)
{
    CHECK(handle == &model && alt == 0 && index == 0 && model.queried == 1 && ++model.pipes == 1);
    pipe->PipeType = UsbdPipeTypeBulk;
    pipe->PipeId = 0x81;
    pipe->MaximumPacketSize = 512;
    if (model.condition == PIPE_ERROR) { SetLastError(ERROR_GEN_FAILURE); return FALSE; }
    if (model.condition == WRONG_PIPE) pipe->PipeId = 0x02;
    if (model.condition == WRONG_TYPE) pipe->PipeType = UsbdPipeTypeInterrupt;
    if (model.condition == WRONG_PACKET) pipe->MaximumPacketSize = 64;
    return TRUE;
}

static BOOL WINAPI control(WINUSB_INTERFACE_HANDLE handle, WINUSB_SETUP_PACKET p,
                           PUCHAR data, ULONG length, PULONG count, LPOVERLAPPED io)
{
    int step = model.packets++;
    CHECK(handle == &model && model.pipes == 1 && !model.freed);
    CHECK(step >= 0 && step < 7 && sizeof(p) == 8);
    CHECK(memcmp(&p, expected_setup[step], 8) == 0);
    CHECK(data && length == p.Length && count && io && io->hEvent);
    model.events[step] = io->hEvent;
    if (model.trace) {
        ULONG i;
        printf("FAKE %d setup=", step + 1);
        for (i = 0; i < sizeof(p); ++i) printf("%02x", ((const BYTE *)&p)[i]);
        printf(" %s data=", step ? "OUT" : "IN ");
        if (!step) printf("%02x", model.configuration);
        else for (i = 0; i < length; ++i) printf("%02x", data[i]);
        printf(" length=%lu\n", length);
    }
    if (!model.cost_at_step || model.cost_at_step == step + 1) model.clock_us += model.submit_us;
    if (!step) data[0] = model.configuration;
    else CHECK(memcmp(data, expected_data[step], length) == 0);
    if (model.fault_at == step + 1) {
        if (model.fault == FAIL_SUBMIT) { SetLastError(ERROR_GEN_FAILURE); return FALSE; }
        if (model.fault >= PENDING_OK) {
            CHECK(!model.pending);
            model.pending = io;
            model.pending_length = length;
            *count = 0;
            if (model.fault <= FAIL_COMPLETE) CHECK(SetEvent(io->hEvent));
            SetLastError(ERROR_IO_PENDING);
            return FALSE;
        }
    }
    *count = length - (model.fault_at == step + 1 && model.fault == SHORT_REPLY);
    return TRUE;
}

static BOOL WINAPI finish(WINUSB_INTERFACE_HANDLE h, LPOVERLAPPED io, PULONG n, BOOL wait)
{
    CHECK(h == &model && model.pending == io && wait);
    CHECK(WaitForSingleObject(io->hEvent, 0) == WAIT_OBJECT_0);
    model.pending = NULL;
    ++model.completions;
    if (model.fault == FAIL_COMPLETE || model.fault == TIMEOUT_CANCEL) {
        SetLastError(ERROR_OPERATION_ABORTED);
        return FALSE;
    }
    *n = model.pending_length - (model.fault == PENDING_SHORT);
    return TRUE;
}

static BOOL WINAPI free_iface(WINUSB_INTERFACE_HANDLE handle)
{
    CHECK(handle == &model && !model.pending && ++model.freed == 1);
    if (model.condition == FREE_ERROR) { SetLastError(ERROR_BUSY); return FALSE; }
    return TRUE;
}

static DWORD WINAPI late_signal(void *event)
{
    Sleep(25);
    CHECK(SetEvent((HANDLE)event));
    return 0;
}

static BOOL WINAPI cancel(HANDLE h, LPOVERLAPPED io)
{
    CHECK(h == model.file && io == model.pending && ++model.cancels == 1);
    if (model.fault == TIMEOUT_CANCEL_DENIED) {
        model.late_worker = CreateThread(NULL, 0, late_signal, io->hEvent, 0, NULL);
        CHECK(model.late_worker);
        SetLastError(ERROR_ACCESS_DENIED);
        return FALSE;
    }
    CHECK(SetEvent(io->hEvent));
    if (model.fault == TIMEOUT_RACE) { SetLastError(ERROR_NOT_FOUND); return FALSE; }
    return TRUE;
}

static BOOL admitted(HANDLE file)
{
    CHECK(file == model.file);
    if (model.condition == STALE || model.condition == TUNER_STARTED)
        return model.packets < model.change_after;
    return TRUE;
}
static ULONGLONG WINAPI ticks(void);
static DWORD WINAPI wait_event(HANDLE event, DWORD ms);
static const struct bench_api api = {
    init, query, pipe_info, control, finish, free_iface, cancel, ticks, wait_event, admitted
};

static unsigned cycles_tested;

static struct bench_result run_with(const struct bench_api *calls)
{
    DWORD flags;
    struct bench_result r;
    model.file = CreateEventW(NULL, TRUE, FALSE, NULL);
    CHECK(model.file);
    ++cycles_tested;
    r = run_cycle(calls, model.file);
    if (model.late_worker) {
        CHECK(WaitForSingleObject(model.late_worker, INFINITE) == WAIT_OBJECT_0);
        CHECK(CloseHandle(model.late_worker));
    }
    for (int i = 0; i < model.packets; ++i) {
        CHECK(!GetHandleInformation(model.events[i], &flags) && GetLastError() == ERROR_INVALID_HANDLE);
    }
    CHECK(!r.close_error);
    CHECK(!GetHandleInformation(model.file, &flags) && GetLastError() == ERROR_INVALID_HANDLE);
    return r;
}

static struct bench_result run_model(void) { return run_with(&api); }

static ULONGLONG WINAPI ticks(void) { return model.clock_us; }

static DWORD WINAPI wait_event(HANDLE event, DWORD ms)
{
    DWORD budget_us = model.packets == 1 ? 1000000 : 300000;
    DWORD spent_us = model.cost_at_step == 0 || model.cost_at_step == model.packets ? model.submit_us : 0;
    DWORD remaining_us = spent_us < budget_us ? budget_us - spent_us : 0;
    DWORD state;
    CHECK(model.pending && event == model.pending->hEvent);
    CHECK(ms == (remaining_us + 999) / 1000);
    state = WaitForSingleObject(event, 0);
    if (state == WAIT_TIMEOUT) model.clock_us += (ULONGLONG)ms * 1000;
    return state;
}

static ULONGLONG WINAPI windows_us(void)
{
    LARGE_INTEGER counter, frequency;
    CHECK(QueryPerformanceFrequency(&frequency) && frequency.QuadPart > 0);
    CHECK(QueryPerformanceCounter(&counter));
    /* Split whole seconds before multiplying to avoid overflow on long uptimes. */
    return (ULONGLONG)(counter.QuadPart / frequency.QuadPart) * 1000000 +
           (ULONGLONG)(counter.QuadPart % frequency.QuadPart) * 1000000 / (ULONGLONG)frequency.QuadPart;
}

static void test_deadlines(void)
{
    struct bench_api realtime = api;
    int at;
    for (at = 1; at <= 7; ++at) {
        struct bench_result r;
        memset(&model, 0, sizeof(model));
        model.configuration = 1;
        model.fault_at = at;
        model.fault = PENDING_OK;
        model.submit_us = 17001;
        r = run_model();
        CHECK(!r.operation_error && !r.free_error && model.completions == 1);
    }
    for (at = 1; at <= 7; ++at) {
        int delta;
        for (delta = -1; delta <= 1; ++delta) {
            struct bench_result r;
            memset(&model, 0, sizeof(model));
            model.configuration = 1;
            model.cost_at_step = at;
            model.submit_us = (DWORD)((at == 1 ? 1000000 : 300000) + delta);
            r = run_model();
            const DWORD expected_error = delta < 0 ? ERROR_SUCCESS : ERROR_TIMEOUT;
            CHECK(r.operation_error == expected_error);
            CHECK(model.packets == (delta < 0 ? 7 : at) && model.freed == 1);
        }
    }
    /* A real Windows wait on an event that the model leaves unsignalled.
     * Scheduling delays cannot turn this intentionally failed IN into a success. */
    memset(&model, 0, sizeof(model));
    model.configuration = 1;
    model.fault_at = 1;
    model.fault = TIMEOUT_CANCEL;
    realtime.now_us = windows_us;
    realtime.wait_event = WaitForSingleObject;
    CHECK(run_with(&realtime).operation_error == ERROR_TIMEOUT && model.packets == 1);
    puts("PASS deadlines: submit time included, +/-1 us and exactly at each limit; QPC timeout on Windows");
}

static void check_system_winusb(void)
{
    /* Only the system copy is loaded. A private event has no USB device path. */
    HMODULE dll = LoadLibraryExW(L"winusb.dll", NULL, LOAD_LIBRARY_SEARCH_SYSTEM32);
    FARPROC symbol;
    initialize_fn initialize;
    WINUSB_INTERFACE_HANDLE unused = NULL;
    HANDLE event;
    DWORD error;
    const char *names[] = {"WinUsb_QueryInterfaceSettings", "WinUsb_QueryPipe", "WinUsb_ControlTransfer",
                           "WinUsb_GetOverlappedResult", "WinUsb_Free"};
    size_t i;
    CHECK(dll);
    for (i = 0; i < ARRAYSIZE(names); ++i) CHECK(GetProcAddress(dll, names[i]));
    symbol = GetProcAddress(dll, "WinUsb_Initialize");
    CHECK(symbol);
    C_ASSERT(sizeof(initialize) == sizeof(symbol));
    memcpy(&initialize, &symbol, sizeof(initialize));
    event = CreateEventW(NULL, TRUE, FALSE, NULL);
    CHECK(event);
    SetLastError(ERROR_SUCCESS);
    CHECK(!initialize(event, &unused));
    error = GetLastError();
    CHECK(error != ERROR_SUCCESS);
    CHECK(CloseHandle(event));
    CHECK(FreeLibrary(dll));
    printf("PASS system WinUSB exports present; Initialize rejected non-device handle, error=%lu\n", error);
}

static void test_nominal(void)
{
    struct bench_result r;
    model.trace = TRUE;
    model.configuration = 1;
    r = run_model();
    CHECK(!r.operation_error && !r.free_error);
    CHECK(model.packets == 7 && model.freed == 1);
    puts("PASS nominal: 1 configuration read, 5 setup writes, 1 shutdown, then release");
}

static void test_transfers(void)
{
    int at, short_reply;
    struct bench_result r;
    for (at = 1; at <= 7; ++at) {
        for (short_reply = 0; short_reply <= 1; ++short_reply) {
            memset(&model, 0, sizeof(model));
            model.configuration = 1; model.fault_at = at; model.fault = short_reply ? SHORT_REPLY : FAIL_SUBMIT;
            r = run_model();
            CHECK(r.operation_error && model.packets == at && model.freed == 1);
        }
    }
    puts("PASS 14 failed/short transfers: no further control calls");
    for (at = 1; at <= 7; ++at) {
        enum model_fault f;
        for (f = PENDING_OK; f <= TIMEOUT_CANCEL; ++f) {
            memset(&model, 0, sizeof(model));
            model.configuration = 1; model.fault_at = at; model.fault = f;
            r = run_model();
            CHECK(model.completions == 1 && !model.pending && model.freed == 1);
            CHECK(model.packets == (f == PENDING_OK ? 7 : at));
            CHECK(model.cancels == (f == TIMEOUT_CANCEL) && !r.cancel_error);
            const DWORD expected_drain = f == TIMEOUT_CANCEL ? ERROR_OPERATION_ABORTED : ERROR_SUCCESS;
            CHECK(r.drain_error == expected_drain);
            if (f == PENDING_OK) CHECK(r.operation_error == ERROR_SUCCESS);
            if (f == PENDING_SHORT) CHECK(r.operation_error == ERROR_BAD_LENGTH);
            if (f == FAIL_COMPLETE) CHECK(r.operation_error == ERROR_OPERATION_ABORTED);
            if (f == TIMEOUT_CANCEL) CHECK(r.operation_error == ERROR_TIMEOUT);
        }
    }
    puts("PASS 28 pending I/O cases: full, short, completion error and timeout at all 7 positions");
}

static void test_session(void)
{
    int at;
    struct bench_result r;
    {
        enum condition c;
        for (c = INIT_ERROR; c <= WRONG_PACKET; ++c) {
            memset(&model, 0, sizeof(model));
            model.configuration = 1; model.condition = c;
            r = run_model();
            CHECK(r.operation_error && !model.packets && model.freed == (c != INIT_ERROR));
        }
    }
    memset(&model, 0, sizeof(model));
    model.configuration = 2;
    r = run_model();
    CHECK(r.operation_error && model.packets == 1 && model.freed == 1);
    for (at = 0; at <= 7; ++at) {
        memset(&model, 0, sizeof(model));
        model.configuration = 1; model.condition = STALE; model.change_after = at;
        r = run_model();
        CHECK(r.operation_error && model.packets == at && model.freed == (at != 0));
    }
    memset(&model, 0, sizeof(model));
    model.configuration = 1; model.condition = TUNER_STARTED; model.change_after = 6;
    r = run_model();
    CHECK(r.operation_error && model.packets == 6 && model.freed == 1);
    puts("PASS admission, interface/pipe map, configuration and session/shutdown guards");
}

static void test_cleanup(void)
{
    struct bench_result r;
    {
        enum model_fault f;
        for (f = TIMEOUT_RACE; f <= TIMEOUT_CANCEL_DENIED; ++f) {
            memset(&model, 0, sizeof(model));
            model.configuration = 1; model.fault_at = 2; model.fault = f;
            r = run_model();
            CHECK(r.operation_error == ERROR_TIMEOUT && model.packets == 2 && model.freed == 1);
            CHECK(model.cancels == 1 && model.completions == 1 && !r.drain_error);
            const DWORD expected_cancel = f == TIMEOUT_RACE ? ERROR_NOT_FOUND : ERROR_ACCESS_DENIED;
            CHECK(r.cancel_error == expected_cancel);
        }
    }
    memset(&model, 0, sizeof(model));
    model.configuration = 1; model.condition = FREE_ERROR; model.fault_at = 2; model.fault = FAIL_SUBMIT;
    r = run_model();
    CHECK(r.operation_error == ERROR_GEN_FAILURE && r.free_error == ERROR_BUSY);
    puts("PASS late success after timeout, cancellation error and independent release error");
}

int main(int argc, char **argv)
{
    if (argc != 1 && (argc != 2 || strcmp(argv[1], "--self-test") != 0)) {
        fputs("Usage: sdr6-winusb-check.exe [--self-test]\n", stderr);
        return 2;
    }
    puts("SDR6 Windows x64 | fake WinUSB transport | no receiver opened");
    check_system_winusb();
    test_nominal();
    test_transfers();
    test_session();
    test_cleanup();
    test_deadlines();
    printf("PASS %u model cycles on Windows; physical USB not tested\n", cycles_tested);
    return 0;
}
