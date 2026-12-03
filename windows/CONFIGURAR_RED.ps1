#Requires -RunAsAdministrator
# Allow RemotePad only on already-private local networks. Never changes a network's category.
$ErrorActionPreference = 'Stop'
if (-not (Get-NetConnectionProfile | Where-Object NetworkCategory -eq 'Private')) {
    throw 'No hay una red privada activa. Revisa tu red de confianza en Configuracion de Windows antes de continuar.'
}
$ruleName = 'RemotePad-Private-LAN'
if (Get-NetFirewallRule -Name $ruleName -ErrorAction SilentlyContinue) {
    Set-NetFirewallRule -Name $ruleName -Enabled True -Direction Inbound -Action Allow -Profile Private
    Get-NetFirewallRule -Name $ruleName | Get-NetFirewallPortFilter | Set-NetFirewallPortFilter -Protocol TCP -LocalPort 48765
    Get-NetFirewallRule -Name $ruleName | Get-NetFirewallAddressFilter | Set-NetFirewallAddressFilter -RemoteAddress LocalSubnet
} else {
    New-NetFirewallRule -Name $ruleName -DisplayName 'RemotePad - LAN privada' -Direction Inbound -Action Allow -Protocol TCP -LocalPort 48765 -Profile Private -RemoteAddress LocalSubnet | Out-Null
}
Write-Host 'RemotePad: TCP 48765 permitido solo en perfil privado y subred local.'
