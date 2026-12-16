$adb = "E:\风雪防护\sdk\platform-tools\adb.exe"
& $adb shell am force-stop com.fengxue.guard | Out-Null
Start-Sleep -Seconds 1
$xml = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>" + "`n<map>`n    <boolean name=`"auto_lock`" value=`"true`" />`n</map>`n"
$tmp = Join-Path $env:TEMP "guard.xml"
[IO.File]::WriteAllText($tmp, $xml, (New-Object System.Text.UTF8Encoding($false)))
& $adb push $tmp /data/local/tmp/guard.xml | Out-Null
& $adb shell "su -c 'cp /data/local/tmp/guard.xml /data/data/com.fengxue.guard/shared_prefs/guard.xml'"
& $adb shell "settings put secure enabled_accessibility_services ''" | Out-Null
Start-Sleep -Seconds 1
& $adb shell "settings put secure enabled_accessibility_services com.fengxue.guard/com.fengxue.guard.GuardAccessibilityService" | Out-Null
Start-Sleep -Seconds 4
"开关已写入 true"