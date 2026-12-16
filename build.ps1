# 风雪防护 一键构建脚本（无需 Gradle / Android Studio）
# 用法：在 PowerShell 里执行  .\build.ps1
# 说明：aapt2 对含中文的绝对路径支持不好，所以全程使用相对路径 + Push-Location
$ErrorActionPreference = "Stop"
Push-Location $PSScriptRoot
try {
    # SDK 自适应：主工程自己在 sdk\ 下；源码工程目录里没有 sdk\，就用同级 ..\sdk\
    if (Test-Path "sdk\build-tools\34.0.0") {
        $Bt         = "sdk\build-tools\34.0.0"
        $AndroidJar = "sdk\platforms\android-34\android.jar"
    } else {
        $Bt         = "..\sdk\build-tools\34.0.0"
        $AndroidJar = "..\sdk\platforms\android-34\android.jar"
    }

    Write-Host "[1/8] 清理构建目录"
    if (Test-Path "build") { Remove-Item "build" -Recurse -Force }
    if (-not (Test-Path "dist")) { New-Item -ItemType Directory -Path "dist" | Out-Null }
    New-Item -ItemType Directory -Path "build\gen" -Force | Out-Null
    New-Item -ItemType Directory -Path "build\classes" -Force | Out-Null
    New-Item -ItemType Directory -Path "build\dex" -Force | Out-Null

    Write-Host "[2/8] 编译资源 (aapt2 compile)"
    & "$Bt\aapt2.exe" compile --dir "app\res" -o "build\res.zip"
    if ($LASTEXITCODE -ne 0) { throw "aapt2 compile 失败" }

    Write-Host "[3/8] 链接资源并生成 R.java (aapt2 link)"
    & "$Bt\aapt2.exe" link `
        -o "build\base.apk" `
        -I $AndroidJar `
        --manifest "app\AndroidManifest.xml" `
        -R "build\res.zip" `
        -A "app\assets" `
        --java "build\gen" `
        --min-sdk-version 21 `
        --target-sdk-version 34 `
        --auto-add-overlay
    if ($LASTEXITCODE -ne 0) { throw "aapt2 link 失败" }

    Write-Host "[4/8] 编译 Java"
    $srcs = @(Get-ChildItem -Path "app\src" -Recurse -Filter *.java |
        ForEach-Object { $_.FullName.Substring($PWD.Path.Length + 1) })
    $srcs += "build\gen\com\fengxue\guard\R.java"
    $libs = (Get-ChildItem "libs\*.jar" | ForEach-Object { $_.FullName }) -join ";"
    # stderr 里有中文警告，用管道接住会让 5.1 抛 NativeCommandError；改重定向到文件再判断退出码
    $jArgs = @("-encoding","UTF-8","-source","8","-target","8","-parameters",
               "-bootclasspath",$AndroidJar,"-classpath",$libs,"-d","build\classes") + $srcs
    $jp = Start-Process -FilePath "javac.exe" -ArgumentList $jArgs -NoNewWindow -Wait -PassThru `
        -RedirectStandardError "build\javac_err.txt" -RedirectStandardOutput "build\javac_out.txt"
    Get-Content "build\javac_err.txt" -ErrorAction SilentlyContinue |
        Where-Object { $_ -match "错误|error:" } | ForEach-Object { Write-Host $_ }
    if ($jp.ExitCode -ne 0) { throw "javac 失败" }

    Write-Host "[5/8] 转为 DEX (d8)"
    # 类文件太多会超出 Windows 命令行 8191 字符上限，先打成 jar 再交给 d8
    if (Test-Path "build\app.jar") { Remove-Item "build\app.jar" -Force }
    & jar cf "build\app.jar" -C "build\classes" .
    if ($LASTEXITCODE -ne 0) { throw "jar 打包失败" }
    & "$Bt\d8.bat" --lib $AndroidJar --min-api 21 --release --output "build\dex" build\app.jar libs\api.jar libs\aidl.jar libs\provider.jar
    if ($LASTEXITCODE -ne 0) { throw "d8 失败" }

    Write-Host "[6/8] 打包 classes.dex 进 APK"
    python "tools\pack.py" "build\base.apk" "build\dex\classes.dex" "build\unsigned.apk"
    if ($LASTEXITCODE -ne 0) { throw "打包失败" }

    Write-Host "[7/8] 对齐 (zipalign)"
    & "$Bt\zipalign.exe" -f -p 4 "build\unsigned.apk" "build\aligned.apk"
    if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

    Write-Host "[8/8] 签名 (apksigner)"
    $ks = "tools\fengxue.keystore"
    # 口令不从脚本里读：优先环境变量 FENGXUE_STORE_PASS，其次 tools\store.pass（两者都不进版本库）。
    $storePass = $env:FENGXUE_STORE_PASS
    if (-not $storePass -and (Test-Path "tools\store.pass")) {
        $storePass = (Get-Content "tools\store.pass" -Raw).Trim()
    }
    if (-not $storePass) {
        throw "没有签名口令：设置环境变量 FENGXUE_STORE_PASS，或写 tools\store.pass（该文件不提交）"
    }
    if (-not (Test-Path $ks)) {
        & keytool -genkeypair -v -keystore $ks -alias fengxue -keyalg RSA -keysize 2048 `
            -validity 10950 -storepass $storePass -keypass $storePass `
            -dname "CN=FengXue Guard, OU=Security, O=FengXue, L=Qingdao, ST=Shandong, C=CN" | Out-Null
    }
    & "$Bt\apksigner.bat" sign --ks $ks --ks-pass "pass:$storePass" --key-pass "pass:$storePass" `
        --min-sdk-version 21 --out "build\signed.apk" "build\aligned.apk"
    if ($LASTEXITCODE -ne 0) { throw "签名失败" }

    Copy-Item "build\signed.apk" "dist\风雪防护-v2.6.2.apk" -Force
    & "$Bt\apksigner.bat" verify --print-certs "build\signed.apk" | Select-Object -First 5

    Write-Host ""
    Write-Host "构建完成"
    Get-Item "dist\风雪防护-v2.6.2.apk" | Select-Object Name, Length, LastWriteTime | Format-List
} finally {
    Pop-Location
}










