# Windows PowerShell 5.1. The JSON is private. No automatic selection or binding.
param([Parameter(Mandatory)][string]$OutputPath)

$ErrorActionPreference = 'Stop'
$report = [ordered]@{
    StartedUtc = [DateTime]::UtcNow.ToString('o')
    Nodes = @()
    Stops = @()
}

function Read-InterfaceValues($node) {
    $path = "HKLM:\SYSTEM\CurrentControlSet\Enum\$($node.InstanceId)"
    $instance = Get-Item -LiteralPath $path
    $node.DeviceParametersPresent = $instance.GetSubKeyNames() -contains 'Device Parameters'
    if (!$node.DeviceParametersPresent) { return }

    $key = Get-Item -LiteralPath "$path\Device Parameters"
    $names = $key.GetValueNames()
    foreach ($name in 'DeviceInterfaceGUID', 'DeviceInterfaceGUIDs') {
        if ($names -notcontains $name) { continue }
        $value = $key.GetValue($name, $null, 'DoNotExpandEnvironmentNames')
        if ($null -eq $value) { throw "Cannot read $name" }
        $node[$name] = @{ Kind = $key.GetValueKind($name).ToString(); Data = $value.PSObject.BaseObject }
    }
}

$fields = 'HardwareIds', 'CompatibleIds', 'ContainerId', 'Parent', 'LocationInfo', 'LocationPaths',
    'ClassGuid', 'Driver', 'MatchingDeviceId', 'DriverInfPath', 'DriverInfSection', 'DriverVersion',
    'DriverProvider', 'Service', 'ProblemCode'
$pattern = '^USB\\VID_0BDA&PID_2838(?:&[^\\]+)?\\[^\\]+$'
try {
    $all = @(Get-PnpDevice | Where-Object InstanceId -match $pattern)
    $present = @(Get-PnpDevice -PresentOnly | Where-Object InstanceId -match $pattern)
    foreach ($device in $all) {
        $id = $device.InstanceId
        $node = [ordered]@{
            InstanceId = $id
            Present = $id -in $present.InstanceId
            Status = $device.Status
            DeviceParametersPresent = $null
            DeviceInterfaceGUID = $null
            DeviceInterfaceGUIDs = $null
        }
        $report.Nodes += $node
        foreach ($field in $fields) { $node[$field] = $null }
        try {
            foreach ($property in Get-PnpDeviceProperty -InstanceId $id) {
                $field = $property.KeyName -replace '^DEVPKEY_Device_', ''
                if ($field -in $fields) { $node[$field] = $property.Data }
            }
        } catch { $report.Stops += "PnP properties $id - $_" }
        try { Read-InterfaceValues $node }
        catch { $report.Stops += "Registry $id - $_" }

        $hardwareId = $id.Split('\')[0..1] -join '\'
        if (!$node.Present -or $hardwareId -notin $node.HardwareIds -or !$node.ContainerId -or
            !$node.Parent -or $null -eq $node.ProblemCode) {
            $report.Stops += "Disconnected, incomplete or inconsistent node $id"
        }
    }

    $parent = @($report.Nodes | Where-Object InstanceId -like 'USB\VID_0BDA&PID_2838\*')
    if ($present.Count -ne 3 -or $all.Count -ne 3 -or $parent.Count -ne 1) {
        $report.Stops += 'Expected one parent and two functions, including saved devices'
    } else {
        $root = $parent[0]
        if (!$root.LocationInfo -and !$root.LocationPaths) { $report.Stops += 'Missing port location' }
        foreach ($role in 'MI_00', 'MI_01') {
            $child = @($report.Nodes | Where-Object InstanceId -like "USB\VID_0BDA&PID_2838&$role\*")
            if ($child.Count -ne 1 -or $child[0].Parent -ne $root.InstanceId -or
                $child[0].ContainerId -ne $root.ContainerId) {
                $report.Stops += "Missing, ambiguous or unrelated $role"
            }
        }
    }
} catch { $report.Stops += "PnP inventory - $_" }

$report.FinishedUtc = [DateTime]::UtcNow.ToString('o')
try {
    $report | ConvertTo-Json -Depth 6 | Out-File -LiteralPath $OutputPath -Encoding utf8 -NoClobber
} catch {
    'STOP: could not save a new private report'
    exit 1
}
if ($report.Stops.Count) {
    'STOP: see Stops in private report'
    exit 2
}
'One PnP group. Check identity, drivers and registry manually.'
exit 0
