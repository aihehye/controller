$adb = Get-Command adb -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
$deviceReady = $false

if ($adb) {
    $devices = & $adb.Source devices
    if ($LASTEXITCODE -eq 0) {
        $devices | Write-Host
        $usbState = & $adb.Source -d get-state 2>$null
        $deviceReady = ($LASTEXITCODE -eq 0 -and $usbState -ceq 'device')
    }
    if (-not $deviceReady) {
        Write-Host 'ADB could not select one authorized USB phone. For ADB diagnostics, use a data cable, enable USB debugging, unlock the phone, and accept the authorization prompt. Disconnect extra USB phones.'
    }
} else {
    Write-Host 'ADB is unavailable. USB tethering can still connect the controller.'
}

Write-Host ''
Write-Host '1. Connect the phone with a USB data cable and enable USB tethering in Android Settings.'
Write-Host '2. Start controller-host.exe on Windows.'
Write-Host '3. In the Android controller app, enter the Windows IPv4 address for the USB adapter. The host listens on UDP port 29870.'
Write-Host ''
Write-Host 'ADB forward/reverse does not support UDP. USB tethering carries both input and rumble.'

$addresses = Get-NetIPAddress -AddressFamily IPv4 -AddressState Preferred -ErrorAction SilentlyContinue |
    Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' } |
    Sort-Object InterfaceAlias, IPAddress

if ($addresses) {
    $addresses | Format-Table InterfaceAlias, IPAddress -AutoSize
} else {
    Write-Host 'No usable Windows IPv4 address found. Enable USB tethering and run this helper again.'
}
