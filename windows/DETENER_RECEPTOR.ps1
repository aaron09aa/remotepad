$ErrorActionPreference = 'Stop'
$pidFile = Join-Path $PSScriptRoot 'receiver.pid'
if (Test-Path -LiteralPath $pidFile) {
    $receiverId = [int](Get-Content -LiteralPath $pidFile)
    $receiverProcess = Get-CimInstance Win32_Process -Filter "ProcessId = $receiverId"
    $expectedRuntime = Join-Path $PSScriptRoot 'runtime\python.exe'
    $expectedScript = Join-Path $PSScriptRoot 'receiver.py'
    if ($receiverProcess -and $receiverProcess.ExecutablePath -eq $expectedRuntime -and $receiverProcess.CommandLine.Contains($expectedScript)) {
        Set-Content -LiteralPath (Join-Path $PSScriptRoot 'receiver.stop') -Value 'stop'
        Wait-Process -Id $receiverId -Timeout 5 -ErrorAction SilentlyContinue
        if (Get-Process -Id $receiverId -ErrorAction SilentlyContinue) { Stop-Process -Id $receiverId }
        Write-Host 'Receptor detenido.'
    } else { Write-Host 'El receptor de esta carpeta no esta activo.' }
} else { Write-Host 'No hay una sesion en segundo plano registrada.' }
