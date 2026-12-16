$ErrorActionPreference = "Continue"
Push-Location $PSScriptRoot
$Sdk  = "E:\风雪防护\sdk"
$Bt   = "$Sdk\build-tools\34.0.0"
$Jar  = "$Sdk\platforms\android-34\android.jar"
$Root = "E:\风雪防护"

Remove-Item -Recurse -Force "classes4","d4" -ErrorAction SilentlyContinue
New-Item -ItemType Directory "classes4" | Out-Null
New-Item -ItemType Directory "d4" | Out-Null

& "$Bt\aapt2.exe" link -o "d4-unsigned.apk" -I $Jar --manifest "AndroidManifest4.xml"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link 失败" }

& javac -encoding UTF-8 -source 8 -target 8 -parameters -bootclasspath $Jar -d "classes4" "src4\com\fengxue\dummy4\Main.java" 2>&1 |
    ForEach-Object { "$_" } | Where-Object { $_ -notmatch "bootstrap class path" -and $_.Trim() -ne "" }
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }

$classes = Get-ChildItem "classes4" -Recurse -Filter *.class | ForEach-Object { $_.FullName }
& "$Bt\d8.bat" --lib $Jar --min-api 21 --output "d4" $classes
if ($LASTEXITCODE -ne 0) { throw "d8 失败" }

python "$Root\tools\pack.py" "d4-unsigned.apk" "d4\classes.dex" "d4-dex.apk"
& "$Bt\zipalign.exe" -f 4 "d4-dex.apk" "d4-aligned.apk"
& "$Bt\apksigner.bat" sign --ks "$Root\tools\fengxue.keystore" --ks-pass "pass:fengxue2026" --key-pass "pass:fengxue2026" --ks-key-alias fengxue --out "dummy4.apk" "d4-aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "签名失败" }
Get-Item "dummy4.apk" | Select-Object Name, Length | Format-List
Pop-Location
