/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "read.h"

static ULONGLONG WINAPI now_us(void)
{
    LARGE_INTEGER counter, frequency;
    QueryPerformanceFrequency(&frequency);
    QueryPerformanceCounter(&counter);
    return counter_us(counter, frequency);
}

const struct reader_api reader = {
    CM_Get_Device_ID_ListW, CM_Get_Device_Interface_ListW, CM_Locate_DevNodeW,
    CM_Get_DevNode_Registry_PropertyW, CreateFileW,
    {WinUsb_Initialize, WinUsb_QueryInterfaceSettings, WinUsb_QueryPipe, WinUsb_ControlTransfer,
     WinUsb_GetOverlappedResult, WinUsb_Free, CancelIoEx, now_us, WaitForSingleObject, NULL, NULL}
};

int wmain(int argc, wchar_t **argv)
{
    return read_once(argc, argv);
}
