# Windows PowerShell script to download real .cact models (Cactus-Compute)
# and Kokoro-82M int8 TTS bundle (sherpa-onnx) for 1-tap import into Lili's app-private storage.
$ErrorActionPreference = "Stop"

$ScriptDir   = Split-Path -Parent $MyInvocation.MyCommand.Path
$ProjectRoot = Split-Path -Parent $ScriptDir
$CacheDir    = Join-Path $ProjectRoot ".offline_bundle"
$KokoroTar   = Join-Path $CacheDir "kokoro-int8-en-v0_19.tar.bz2"
$KokoroZip   = Join-Path $CacheDir "kokoro-int8-en-v0_19.zip"
$KokoroDir   = Join-Path $CacheDir "kokoro-int8-en-v0_19"
$KokoroUrl   = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-en-v0_19.tar.bz2"

New-Item -ItemType Directory -Force -Path $CacheDir | Out-Null

$Models = @(
    @{ Name = "whistle.cact"; Url = "https://huggingface.co/Cactus-Compute/whistle/resolve/main/whistle.cact" },
    @{ Name = "mirage.cact";  Url = "https://huggingface.co/Cactus-Compute/mirage/resolve/main/mirage.cact" },
    @{ Name = "needle3.cact"; Url = "https://huggingface.co/Cactus-Compute/needle3/resolve/main/needle3.cact" }
)

Write-Host "[1/3] Downloading real .cact models from Hugging Face..."
foreach ($m in $Models) {
    $Dest = Join-Path $CacheDir $m.Name
    Write-Host "  -> $($m.Name)"
    Invoke-WebRequest -Uri $m.Url -OutFile $Dest
}
Get-ChildItem $CacheDir -Filter "*.cact" | Select-Object Name, @{N="MB";E={[math]::Round($_.Length/1MB,1)}}

Write-Host "[2/3] Downloading Kokoro-82M int8 TTS bundle (sherpa-onnx)..."
Invoke-WebRequest -Uri $KokoroUrl -OutFile $KokoroTar
if (Test-Path $KokoroDir) { Remove-Item -Recurse -Force $KokoroDir }
if (Test-Path $KokoroZip) { Remove-Item -Force $KokoroZip }
tar -xjf $KokoroTar -C $CacheDir
Compress-Archive -Path $KokoroDir -DestinationPath $KokoroZip -Force
Get-Item $KokoroZip | Select-Object Name, @{N="MB";E={[math]::Round($_.Length/1MB,1)}}

Write-Host "[3/3] Pushing offline bundle to phone Downloads (/sdcard/Download)..."
if (Get-Command adb -ErrorAction SilentlyContinue) {
    foreach ($m in $Models) {
        adb push (Join-Path $CacheDir $m.Name) "/sdcard/Download/$($m.Name)"
    }
    adb push $KokoroZip "/sdcard/Download/kokoro-int8-en-v0_19.zip"
    Write-Host "Done. Open Lili and tap 'Import Model / Kokoro (.cact, .zip, .onnx)' to import into app-private files/models/."
} else {
    Write-Host "INFO: adb not installed. Copy the .cact files and kokoro-int8-en-v0_19.zip from $CacheDir to your phone's Downloads folder and import inside Lili."
}
