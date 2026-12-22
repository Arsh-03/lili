# PowerShell counterpart of fetch_offline_bundle.sh for Windows.
# Downloads Cactus android-arm64 runtime + .cact models and pushes them via adb.
$ErrorActionPreference = "Stop"

$ScriptDir   = Split-Path -Parent $MyInvocation.MyCommand.Path
$ProjectRoot = Split-Path -Parent $ScriptDir
$CacheDir    = Join-Path $ProjectRoot ".offline_bundle"
$CactusDir   = Join-Path $ProjectRoot "app\src\main\cpp\third_party\cactus"
$DeviceDir   = "/sdcard/JarvisModels"

New-Item -ItemType Directory -Force -Path $CacheDir | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $CactusDir "include") | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $CactusDir "lib\arm64-v8a") | Out-Null

Write-Host "[1/4] Checking for cactus CLI..."
if (-not (Get-Command cactus -ErrorAction SilentlyContinue)) {
    Write-Error "cactus CLI not found. Install from https://github.com/cactus-compute/cactus first."
}

Write-Host "[2/4] Downloading android-arm64 runtime and .cact models..."
foreach ($Model in @("whistle", "mirage", "needle3")) {
    Write-Host "  -> Fetching $Model..."
    cactus download android-arm64 --model $Model --out (Join-Path $CacheDir $Model)
}

Write-Host "[3/4] Staging cactus.h and libcactus.a..."
$Header = Get-ChildItem -Path $CacheDir -Recurse -Filter "cactus.h" | Select-Object -First 1
$Lib    = Get-ChildItem -Path $CacheDir -Recurse -Filter "libcactus.a" | Select-Object -First 1
if ($Header -and $Lib) {
    Copy-Item $Header.FullName (Join-Path $CactusDir "include\cactus.h") -Force
    Copy-Item $Lib.FullName    (Join-Path $CactusDir "lib\arm64-v8a\libcactus.a") -Force
    Write-Host "  -> Staged cactus.h and libcactus.a"
} else {
    Write-Warning "cactus.h or libcactus.a not found under $CacheDir. Copy them manually into $CactusDir."
}

Write-Host "[4/4] Pushing .cact files to device ($DeviceDir)..."
if (Get-Command adb -ErrorAction SilentlyContinue) {
    adb shell "mkdir -p $DeviceDir $DeviceDir/kokoro $DeviceDir/fallback"
    Get-ChildItem -Path $CacheDir -Recurse -Filter "*.cact" | ForEach-Object {
        adb push $_.FullName "$DeviceDir/"
    }
    adb shell "ls -lh $DeviceDir"
} else {
    Write-Host "INFO: adb not found. Push .cact files manually to $DeviceDir once adb is available."
}
