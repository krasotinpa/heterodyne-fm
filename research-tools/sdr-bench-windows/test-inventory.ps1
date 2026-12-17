# Windows PowerShell 5.1. All PnP and registry inputs are local fakes.
$ErrorActionPreference = 'Stop'
$usb = 'USB\VID_0BDA&PID_2838'
$root = "$usb\PRIVATE"
$zero = "$usb&MI_00\A"
$one = "$usb&MI_01\B"
$guid = '{C7D7C2C5-0E48-45EB-A5F1-8B001EAD3530}'

function Get-PnpDevice([switch]$PresentOnly) {
    if ($case -eq 'enumeration') { throw 'PRIVATE' }
    $ids = @($root, $zero, $one, 'USB\VID_0BDA&PID_28380\unrelated')
    if ($case -eq 'missing') { $ids = @($root, $zero) }
    if ($case -eq 'extra' -or ($case -eq 'saved' -and !$PresentOnly)) { $ids += "$usb\OLD" }
    foreach ($id in $ids) {
        [pscustomobject]@{ InstanceId = $id; Status = 'OK' }
    }
}

function Get-PnpDeviceProperty($InstanceId) {
    if ($case -eq 'properties' -and $InstanceId -eq $one) { throw 'PRIVATE' }
    $data = @{
        HardwareIds = @($InstanceId.Split('\')[0..1] -join '\')
        CompatibleIds = @('USB\Class_ff')
        ProblemCode = 28
        Parent = $root
        ContainerId = 'c0dedead-c0de-c0de-c0de-c0dedeadc0de'
        LocationPaths = @('PCIROOT(0)#USB(1)')
        LocationInfo = 'Port_#0001.Hub_#0003'
    }
    if ($InstanceId -eq $root) {
        $data.Parent = 'USB\HUB\X'
        $data.DriverInfPath = 'usb.inf'
        $data.Service = 'usbccgp'
        $data.ProblemCode = 0
    }
    if ($InstanceId -eq $zero) {
        switch ($case) {
            'bound' { $data.Service = 'WinUSB'; $data.DriverInfPath = 'winusb.inf'; $data.ProblemCode = 0 }
            'orphan' { $data.Parent = 'other' }
            'container' { $data.ContainerId = 'other' }
            'unknown' { $data.Remove('ProblemCode') }
            'ids' { $data.HardwareIds = @('other') }
        }
    }
    foreach ($key in $data.Keys) {
        [pscustomobject]@{ KeyName = "DEVPKEY_Device_$key"; Data = $data[$key] }
    }
}

function Get-Item($LiteralPath) {
    $target = "HKLM:\SYSTEM\CurrentControlSet\Enum\$zero\Device Parameters"
    if ($LiteralPath -eq $target -and $case -eq 'denied') { throw 'PRIVATE' }
    $item = [pscustomobject]@{ Target = ($LiteralPath -eq $target) }
    $item | Add-Member ScriptMethod GetSubKeyNames { if ($case -ne 'no-parameters') { 'Device Parameters' } }
    $item | Add-Member ScriptMethod GetValueNames {
        if ($this.Target -and $case -eq 'bound') { 'DeviceInterfaceGUIDs' }
        if ($this.Target -and $case -eq 'old') { 'DeviceInterfaceGUID'; 'DeviceInterfaceGUIDs' }
    }
    $item | Add-Member ScriptMethod GetValueKind {
        if ($args[0] -eq 'DeviceInterfaceGUID') { 'String' } else { 'MultiString' }
    }
    $item | Add-Member ScriptMethod GetValue {
        if ($args[0] -eq 'DeviceInterfaceGUID') { return 'other' }
        if ($case -eq 'old') { return ,@('first', 'second') }
        return ,@($guid)
    }
    $item
}

$path = [IO.Path]::Combine([IO.Path]::GetTempPath(), [IO.Path]::GetRandomFileName())
$valid = 'before', 'bound', 'old', 'no-parameters'
$invalid = 'extra', 'saved', 'missing', 'orphan', 'container', 'unknown', 'ids', 'denied', 'properties', 'enumeration'
foreach ($case in ($valid + $invalid)) {
    try {
        $output = & "$PSScriptRoot\inventory.ps1" -OutputPath $path
        $expected = if ($case -in $valid) { 0 } else { 2 }
        if ($LASTEXITCODE -ne $expected -or $output -cmatch 'PRIVATE') { throw "Result: $case" }
        $report = Get-Content -Raw -Encoding utf8 -LiteralPath $path | ConvertFrom-Json
        if (($expected -eq 0) -ne ($report.Stops.Count -eq 0)) { throw "Stops: $case" }
        $node = $report.Nodes | Where-Object InstanceId -eq $zero
        switch ($case) {
            'before' {
                if ($report.Nodes.Count -ne 3 -or $node.ProblemCode -ne 28 -or $node.Service -or
                    $node.DeviceInterfaceGUIDs -or !$node.DeviceParametersPresent -or
                    $node.HardwareIds[0] -ne "$usb&MI_00" -or $node.LocationPaths[0] -ne 'PCIROOT(0)#USB(1)') {
                    throw 'Baseline'
                }
                $again = & "$PSScriptRoot\inventory.ps1" -OutputPath $path
                if ($LASTEXITCODE -ne 1) { throw 'Overwrite' }
            }
            'bound' {
                if ($node.DeviceInterfaceGUIDs.Kind -ne 'MultiString' -or $node.DeviceInterfaceGUIDs.Data[0] -ne $guid -or
                    $node.Service -ne 'WinUSB' -or $node.DriverInfPath -ne 'winusb.inf') { throw 'Binding' }
            }
            'old' {
                if ($node.DeviceInterfaceGUID.Data -ne 'other' -or
                    ($node.DeviceInterfaceGUIDs.Data -join ',') -ne 'first,second') { throw 'Previous values' }
            }
            'no-parameters' { if ($false -ne $node.DeviceParametersPresent) { throw 'Missing key' } }
            'saved' {
                $saved = $report.Nodes | Where-Object InstanceId -eq "$usb\OLD"
                if ($false -ne $saved.Present) { throw 'Saved device' }
            }
        }
    } finally {
        [IO.File]::Delete($path)
    }
}
'PASS inventory (fake PnP and registry)'
