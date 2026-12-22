# End-to-end test of in-app updates, run by ci.yml on a throwaway Windows
# machine: installs each old build, points it at a stand-in for GitHub, and checks
# that it replaces itself with the new build and reopens.
# Don't run it on a PC with Nectar installed; it uninstalls Nectar.
param(
    [Parameter(Mandatory)][string[]]$OldMsi,
    [Parameter(Mandatory)][string]$NewMsi,
    [Parameter(Mandatory)][string]$NewVersion,
    [Parameter(Mandatory)][int]$NewBuild
)
$ErrorActionPreference = 'Stop'
if ($env:CI -ne 'true') { throw 'Only for CI: this uninstalls Nectar.' }

$root = (Resolve-Path "$PSScriptRoot/../..").Path
$work = Join-Path $env:RUNNER_TEMP 'update-test'
$updates = Join-Path $env:LOCALAPPDATA 'NectarUpdates'
New-Item -ItemType Directory -Force $work | Out-Null
Copy-Item $NewMsi "$work/nectar-windows.msi"

function Invoke-Msi([string]$Arguments) {
    $code = (Start-Process msiexec.exe -ArgumentList $Arguments -Wait -PassThru).ExitCode
    if ($code -ne 0) { throw "msiexec $Arguments failed with $code" }
}

# Sign the new build with a throwaway key, using the release script.
& keytool -genkeypair -keystore "$work/test.p12" -storetype PKCS12 -storepass testing -alias test -keyalg RSA -dname CN=Test
if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
$env:NECTAR_KEYSTORE_BASE64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes("$work/test.p12"))
$env:NECTAR_KEYSTORE_PASSWORD = 'testing'
$env:NECTAR_KEY_PASSWORD = 'testing'
$env:NECTAR_KEY_ALIAS = 'test'
& java "$root/.github/scripts/SignUpdate.java" "$work/nectar-windows.msi" $NewVersion $NewBuild nightly
if ($LASTEXITCODE -ne 0) { throw 'Signing failed' }
$certificate = [Convert]::FromBase64String((Get-Content "$work/nectar-windows.json.sig" | ConvertFrom-Json).certificate)
$signer = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($certificate))

$server = Start-Process python -ArgumentList "`"$PSScriptRoot/fake_github.py`" `"$work`" 8765" -PassThru -NoNewWindow
try {
    # The default folder, then a chosen one with a space in its name.
    $folders = "$env:LOCALAPPDATA\Nectar", "$env:LOCALAPPDATA\Nectar Test Folder"
    for ($n = 0; $n -lt $OldMsi.Count; $n++) {
        $folder = $folders[$n % 2]
        $old = (Resolve-Path $OldMsi[$n]).Path
        Write-Host "== Updating $old in $folder"
        Remove-Item -Recurse -Force $updates -ErrorAction SilentlyContinue
        Invoke-Msi "/i `"$old`" /qn INSTALLDIR=`"$folder`""
        $exe = "$folder\Nectar.exe"
        $cfg = "$folder\app\Nectar.cfg"
        if (-not (Test-Path $exe)) { throw "Nectar wasn't installed in $folder" }
        # Into the section that's there: the launcher lets a second [JavaOptions] replace the first.
        $options = @(
            '[JavaOptions]'
            'java-options=-Dnectar.update.channel=nightly'
            'java-options=-Dnectar.update.api=http://127.0.0.1:8765'
            "java-options=-Dnectar.update.signer=$signer"
            'java-options=-Dnectar.update.autoInstall=true'
        )
        $lines = Get-Content $cfg | Where-Object { $_ -notlike '*-Dnectar.update.channel=*' }
        if ($lines -notcontains '[JavaOptions]') { throw "Unexpected Nectar.cfg:`n$($lines -join "`n")" }
        Set-Content $cfg ($lines | ForEach-Object { if ($_ -eq '[JavaOptions]') { $options } else { $_ } })
        $started = Get-Date
        Start-Process $exe

        $ok = $false
        for ($i = 0; $i -lt 60 -and -not $ok; $i++) {
            Start-Sleep -Seconds 3
            $log = Get-Content "$updates\update.log" -Raw -ErrorAction SilentlyContinue
            $ok = $log -match "Updated to \S+, running $([regex]::Escape($NewVersion))"
        }
        Write-Host "Took $([int]((Get-Date) - $started).TotalSeconds) s. update.log:"
        Get-Content "$updates\*.log" -Exclude install.log -ErrorAction SilentlyContinue | Write-Host
        if (-not $ok) {
            Get-Process Nectar, msiexec, powershell -ErrorAction SilentlyContinue | Format-Table Id, Name, Path | Out-Host
            Get-Content $cfg -ErrorAction SilentlyContinue | Write-Host
            Get-Content "$updates\install.log" -Tail 60 -ErrorAction SilentlyContinue | Write-Host
            throw 'Nectar did not update itself'
        }
        # The new version logged that line itself, so it's running; check it's the installed one.
        $running = @(Get-Process Nectar | Where-Object Path -eq $exe)
        if ($running.Count -eq 0) { throw 'The new version is not running from the same folder' }
        $running | Stop-Process -Force
        Start-Sleep -Seconds 2
        Invoke-Msi "/x `"$work\nectar-windows.msi`" /qn"
    }
} finally {
    Stop-Process -Id $server.Id -Force -ErrorAction SilentlyContinue
}
Write-Host 'In-app update works.'
