# Windows PowerShell script to download verified real .cact models from Hugging Face
# (Cactus-Compute) and push them to /sdcard/JarvisModels/ via adb.
$ErrorActionPreference = "Stop"

$ScriptDir   = Split-Path -Parent $MyInvocation.MyCommand.Path
$ProjectRoot = Split-Path -Parent $ScriptDir
$CacheDir    = Join-Path $ProjectRoot ".offline_bundle"
$DeviceDir   = "/sdcard/JarvisModels"

New-Item -ItemType Directory -Force -Path $CacheDir | Out-Null

$Models = @(
    @{ Name = "whistle.cact"; Url = "https://huggingface.co/Cactus-Compute/whistle/resolve/main/whistle.cact" },
    @{ Name = "mirage.cact";  Url = "https://huggingface.co/Cactus-Compute/mirage/resolve/main/mirage.cact" },
    @{ Name = "needle3.cact"; Url = "https://huggingface.co/Cactus-Compute/needle3/resolve/main/needle3.cact" }
)

Write-Host "[1/2] Downloading real .cact models from Hugging Face..."
foreach ($m in $Models) {
    $Dest = Join-Path $CacheDir $m.Name
    Write-Host "  -> $($m.Name)"
    Invoke-WebRequest -Uri $m.Url -OutFile $Dest
}
Get-ChildItem $CacheDir -Filter "*.cact" | Select-Object Name, @{N="MB";E={[math]::Round($_.Length/1MB,1)}}

Write-Host "[2/2] Pushing .cact files to device ($DeviceDir)..."
if (Get-Command adb -ErrorAction SilentlyContinue) {
    adb shell "mkdir -p $DeviceDir $DeviceDir/kokoro $DeviceDir/fallback"
    foreach ($m in $Models) {
        adb push (Join-Path $CacheDir $m.Name) "$DeviceDir/$($m.Name)"
    }
    adb shell "ls -lh $DeviceDir"
} else {
    Write-Host "INFO: adb not installed. Copy the 3 .cact files from $CacheDir to $DeviceDir on your phone."
}
