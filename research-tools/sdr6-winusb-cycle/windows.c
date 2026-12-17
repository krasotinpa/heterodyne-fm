/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "read.h"

static ULONGLONG WINAPI now_us(void)
{
    LARGE_INTEGER counter, frequency;
    QueryPerformanceFrequency(&frequency);
    QueryPerformanceCounter(&counter);
    return counter_us(counter, frequency);
}

static void sleep_ms(unsigned ms)
{
    const ULONGLONG start = now_us();
    const ULONGLONG minimum = (ULONGLONG)ms * 1000;
    ULONGLONG elapsed = 0;
    while (elapsed < minimum) {
        Sleep((DWORD)((minimum - elapsed + 999) / 1000));
        elapsed = now_us() - start;
    }
}

#ifndef SDR6_TIMER_TEST
int wmain(int argc, wchar_t **argv)
{
    /* MSVC resolves imported function addresses at run time. */
    const struct reader_api reader = {
        CM_Get_Device_ID_ListW, CM_Get_Device_Interface_ListW, CM_Locate_DevNodeW,
        CM_Get_Device_IDW, CM_Get_DevNode_Registry_PropertyW, CreateFileW,
        {WinUsb_Initialize, WinUsb_QueryInterfaceSettings, WinUsb_QueryPipe, WinUsb_ControlTransfer,
         WinUsb_GetOverlappedResult, WinUsb_Free, CancelIoEx, now_us, WaitForSingleObject, NULL, NULL,
         WinUsb_ReadPipe, CreateFileW, WriteFile, FlushFileBuffers, CloseHandle, sleep_ms}
    };
    return cycle_once(argc, argv, &reader);
}
#endif
