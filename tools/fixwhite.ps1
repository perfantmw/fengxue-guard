$ErrorActionPreference = "Continue"
$adb = "E:\风雪防护\sdk\platform-tools\adb.exe"
& $adb shell am force-stop com.fengxue.guard | Out-Null
Start-Sleep -Seconds 1
$p = "/data/data/com.fengxue.guard/shared_prefs/fengxue.xml"
$xml = (& $adb shell "su -c 'cat $p'") -join "`n"
$xml = $xml -replace '\s*<string>com\.fengxue\.dummy4</string>', ''
$xml = $xml -replace '\s*<string>fx\.lab\.locker</string>', ''
$tmp = Join-Path $env:TEMP "fxclean.xml"
[IO.File]::WriteAllText($tmp, $xml, (New-Object System.Text.UTF8Encoding($false)))
& $adb push $tmp /data/local/tmp/fxclean.xml | Out-Null
& $adb shell "su -c 'cp /data/local/tmp/fxclean.xml $p'"
& $adb shell "settings put secure enabled_accessibility_services ''"
Start-Sleep -Seconds 1
& $adb shell "settings put secure enabled_accessibility_services com.fengxue.guard/com.fengxue.guard.GuardAccessibilityService"
Start-Sleep -Seconds 3
$now = (& $adb shell "su -c 'cat $p'") -join "`n"
$lines = ($now -split "`n") | Where-Object { $_ -match '<string>moe|<string>com\.|fx\.lab|<string>bin|<string>me\.' }
"白名单现状:"
$lines | ForEach-Object { $_.Trim() }