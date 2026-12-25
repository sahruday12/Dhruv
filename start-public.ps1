# Starts the Dhruv server and a Cloudflare quick tunnel to it, then prints the public address.
# The address changes every time: put it in Dhruv -> Settings -> Server address -> Save & test.
# Close this window (or press Ctrl+C) to stop both.

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$java = Join-Path $env:ProgramFiles 'Android\Android Studio\jbr\bin\java.exe'
if (-not (Test-Path $java)) { $java = 'java' }
$jar = "$root\proxy\build\libs\dhruv-proxy-1.0.0.jar"
if (-not (Test-Path "$root\server\.env")) {
    Write-Host "Copy server\.env.example to server\.env and fill in DHRUV_TOKEN and GEMINI_API_KEY first." -ForegroundColor Red
    exit 1
}
if (-not (Test-Path $jar)) {
    Write-Host "Building the server (first run only)..."
    if (-not $env:JAVA_HOME -and $java -ne 'java') { $env:JAVA_HOME = Split-Path (Split-Path $java) }
    & "$root\gradlew.bat" -q -p "$root\proxy" bootJar
    if (-not (Test-Path $jar)) { Write-Host "The server build failed." -ForegroundColor Red; exit 1 }
}
$cloudflared = "$root\tools\cloudflared\cloudflared.exe"
if (-not (Test-Path $cloudflared)) { $cloudflared = (Get-Command cloudflared -ErrorAction SilentlyContinue).Source }
if (-not $cloudflared) {
    Write-Host "cloudflared is missing. Install it with: winget install Cloudflare.cloudflared" -ForegroundColor Red
    exit 1
}
if (Get-NetTCPConnection -LocalPort 8787 -State Listen -ErrorAction SilentlyContinue) {
    Write-Host "Port 8787 is in use: Dhruv's server is probably already running. Close that window first." -ForegroundColor Red
    exit 1
}
# Runs in the proxy folder: it reads ..\server\.env for the keys.
$server = Start-Process -FilePath $java -ArgumentList '-jar', "`"$jar`"" `
    -WorkingDirectory "$root\proxy" -NoNewWindow -PassThru

$log = Join-Path $env:TEMP 'dhruv-tunnel.log'
Remove-Item $log -ErrorAction SilentlyContinue
$tunnel = Start-Process -FilePath $cloudflared `
    -ArgumentList 'tunnel', '--no-autoupdate', '--url', 'http://127.0.0.1:8787' `
    -RedirectStandardError $log -NoNewWindow -PassThru

try {
    $url = $null
    for ($i = 0; $i -lt 60 -and -not $url; $i++) {
        Start-Sleep -Seconds 1
        if (Test-Path $log) {
            $m = Select-String -Path $log -Pattern 'https://[a-z0-9-]+\.trycloudflare\.com' | Select-Object -First 1
            if ($m) { $url = $m.Matches[0].Value }
        }
    }
    if ($url) {
        Write-Host ""
        Write-Host "Dhruv is public at: $url" -ForegroundColor Yellow
        $adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
        $phone = if (Test-Path $adb) { & $adb devices | Select-String "\tdevice$" }
        if ($phone) {
            & $adb shell am start -n com.sahruday.dhruv/.ui.SetServerAddress --es url $url | Out-Null
            Write-Host "Sent to your phone over USB: confirm it there with your fingerprint."
        } else {
            Write-Host "Put it in Dhruv -> Settings -> Server address, then Save & test."
        }
        Write-Host "Keep this window open. Ctrl+C stops the server and the tunnel."
    } else {
        Write-Host "The tunnel didn't report an address. See $log" -ForegroundColor Red
    }
    Wait-Process -Id $server.Id
} finally {
    foreach ($p in @($tunnel, $server)) { if ($p -and -not $p.HasExited) { Stop-Process -Id $p.Id -Force } }
}
