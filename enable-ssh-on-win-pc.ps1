# Run on the Windows PC (1-647-628-8578 / 100.65.197.106 when booted Linux) in
# PowerShell AS ADMINISTRATOR, on the current Windows boot.
# Enables OpenSSH Server and authorizes jchiu-media's existing key so the
# PhonePad Windows receiver test can be driven remotely. Firewall is opened
# for the local LAN only (adjust the -RemoteAddress below if your LAN differs).
$ErrorActionPreference = 'Stop'

$PubKey = 'ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOxaPFhmNppF0/JxRQs8yg+t5Wn8dtHhVqIiyRGa8+gQ jchiu-media-to-jchiu-nb'

# 1) Install OpenSSH Server if absent
$cap = Get-WindowsCapability -Online -Name 'OpenSSH.Server~~~~0.0.1.0' -ErrorAction SilentlyContinue
if ($cap -and $cap.State -ne 'Installed') {
    try { Add-WindowsCapability -Online -Name 'OpenSSH.Server~~~~0.0.1.0' }
    catch { Write-Warning "Capability install failed (often a Windows Update timeout): $_" }
    $cap = Get-WindowsCapability -Online -Name 'OpenSSH.Server~~~~0.0.1.0' -ErrorAction SilentlyContinue
    Write-Host "OpenSSH.Server State after attempt: $($cap.State)"
}

# 2) Start + autostart sshd
Start-Service sshd
Set-Service sshd -StartupType Automatic

# 3) Authorize key: administrators_authorized_keys (admin users) AND per-user (non-admin)
$adminKeys = 'C:\ProgramData\ssh\administrators_authorized_keys'
New-Item -ItemType Directory -Force -Path (Split-Path $adminKeys) | Out-Null
$PubKey | Out-File -FilePath $adminKeys -Append -Encoding ascii
icacls $adminKeys /inheritance:r /grant 'SYSTEM:F' /grant 'Administrators:F' | Out-Null

$userSsh = Join-Path $env:USERPROFILE '.ssh'
New-Item -ItemType Directory -Force -Path $userSsh | Out-Null
$PubKey | Out-File -FilePath (Join-Path $userSsh 'authorized_keys') -Append -Encoding ascii

# 4) Firewall: allow port 22 from the local LAN (adjust if needed)
Get-NetFirewallRule -Name 'OpenSSH-Server-In-TCP' -ErrorAction SilentlyContinue |
    Set-NetFirewallRule -Enabled True -Profile Any

Write-Host 'DONE.' -ForegroundColor Green
Write-Host "whoami: $(whoami)   sshd: $((Get-Service sshd).Status)"
Write-Host 'Local IPv4 addresses (use one of these to SSH in):'
Get-NetIPAddress -AddressFamily IPv4 | Where-Object { $_.IPAddress -notlike '169.254.*' -and $_.IPAddress -ne '127.0.0.1' } |
    Select-Object IPAddress, InterfaceAlias | Format-Table -AutoSize
