# 重建验收用模拟器（AVD agallary）并灌入测试素材。PowerShell 运行：
#   powershell -ExecutionPolicy Bypass -File tools\emulator-setup.ps1
# 步骤：装 emulator + API 34 x86_64 系统镜像 → 建 AVD → 改 config.ini → 无窗口启动 → 生成并推送测试素材 → 触发媒体扫描。
$ErrorActionPreference = 'Stop'
$env:JAVA_HOME = 'D:\Apps\jdk-17'; $env:ANDROID_HOME = 'D:\Apps\Android\Sdk'; $env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$sdk = $env:ANDROID_HOME; $proj = Split-Path $PSScriptRoot -Parent
$adb = "$sdk\platform-tools\adb.exe"; $sm = "$sdk\cmdline-tools\latest\bin\sdkmanager.bat"; $am = "$sdk\cmdline-tools\latest\bin\avdmanager.bat"
$img = 'system-images;android-34;default;x86_64'

if (-not (Test-Path "$sdk\emulator\emulator.exe") -or -not (Test-Path "$sdk\system-images\android-34\default\x86_64")) {
  "y`ny`ny`ny`ny`n" | & $sm --sdk_root=$sdk --licenses | Out-Null
  & $sm --sdk_root=$sdk emulator $img | Select-Object -Last 2
}
if (-not (Test-Path "$env:USERPROFILE\.android\avd\agallary.avd")) {
  'no' | & $am create avd -n agallary -k $img -d pixel_6 --force | Select-Object -Last 1
  $cfg = "$env:USERPROFILE\.android\avd\agallary.avd\config.ini"
  (Get-Content $cfg) -replace '^hw.ramSize=.*', 'hw.ramSize=3072' -replace '^disk.dataPartition.size=.*', 'disk.dataPartition.size=8G' `
    -replace '^hw.gpu.enabled=.*', 'hw.gpu.enabled=yes' -replace '^hw.gpu.mode=.*', 'hw.gpu.mode=host' -replace '^hw.keyboard=.*', 'hw.keyboard=yes' |
    Set-Content $cfg -Encoding ascii
}
$log = "$proj\tmp\emulator.log"
Start-Process "$sdk\emulator\emulator.exe" -ArgumentList '-avd', 'agallary', '-no-window', '-no-audio', '-no-boot-anim', '-gpu', 'host', '-memory', '3072', '-no-snapshot-save' `
  -RedirectStandardOutput $log -RedirectStandardError "$log.err" -WindowStyle Hidden
& $adb wait-for-device
for ($i = 0; $i -lt 120; $i++) { if ((& $adb shell getprop sys.boot_completed 2>$null) -match '1') { "booted after $($i * 2)s"; break }; Start-Sleep 2 }

# 测试素材
$work = "$proj\tmp\emu-media"
if (-not (Test-Path "$work\lib\Camera")) { python -I "$proj\tools\gen_library.py" "$work\lib" 12000 }
if (-not (Test-Path "$work\extra\ScanTest")) { python -I "$proj\tools\gen_extra_media.py" "$work\extra" "$proj\tmp\20261121-media-samples" }
Push-Location $work
& tar -cf lib.tar -C lib .
& tar -cf extra.tar -C extra .
& $adb push lib.tar /data/local/tmp/lib.tar | Select-Object -Last 1
& $adb push extra.tar /data/local/tmp/extra.tar | Select-Object -Last 1
& $adb shell 'mkdir -p /sdcard/DCIM && cd /sdcard/DCIM && tar -xf /data/local/tmp/lib.tar && cd /sdcard && tar -xf /data/local/tmp/extra.tar && rm /data/local/tmp/lib.tar /data/local/tmp/extra.tar'
Remove-Item lib.tar, extra.tar
Pop-Location
& $adb shell content call --uri content://media/ --method scan_volume --arg external_primary | Out-Null
"images: " + ((& $adb shell content query --uri content://media/external/images/media --projection _id) | Measure-Object).Count
"audio:  " + ((& $adb shell content query --uri content://media/external/audio/media --projection _id) | Measure-Object).Count
"video:  " + ((& $adb shell content query --uri content://media/external/video/media --projection _id) | Measure-Object).Count
