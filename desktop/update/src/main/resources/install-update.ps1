# Started by Nectar (WindowsInstaller.kt) just before it quits: waits for it to
# close, installs the new version over it and opens it again.
param(
    [Parameter(Mandatory)][string]$Msi,
    [Parameter(Mandatory)][string]$App,
    [Parameter(Mandatory)][string]$Version,
    [Parameter(Mandatory)][string]$Result,
    [Parameter(Mandatory)][string]$Log
)
$ErrorActionPreference = 'Stop'

function Get-Running {
    @(Get-Process -Name ([IO.Path]::GetFileNameWithoutExtension($App)) -ErrorAction SilentlyContinue |
        Where-Object { $_.Path -eq $App })
}

$code = -1
try {
    $deadline = (Get-Date).AddSeconds(30)
    while ((Get-Running).Count -gt 0 -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 250 }
    # Still open after 30 seconds: it's stuck, and the files can't be replaced under it.
    Get-Running | Stop-Process -Force -ErrorAction SilentlyContinue
    Start-Sleep -Milliseconds 500

    # Same folder as now, in case it was changed when Nectar was first installed.
    $folder = [IO.Path]::GetDirectoryName($App)
    $arguments = "/i `"$Msi`" /passive /norestart INSTALLDIR=`"$folder`" /L*v `"$Log`""
    for ($try = 0; $try -lt 10; $try++) {
        $code = (Start-Process -FilePath "$env:SystemRoot\System32\msiexec.exe" -ArgumentList $arguments -Wait -PassThru).ExitCode
        # 1618: Windows is busy with another install.
        if ($code -ne 1618) { break }
        Start-Sleep -Seconds 15
    }
} catch {
    Write-Output $_
} finally {
    [IO.File]::WriteAllText($Result, "$Version $code")
    # A failed install is rolled back by Windows, so this opens the old version.
    if (Test-Path -LiteralPath $App) { Start-Process -FilePath $App }
}
