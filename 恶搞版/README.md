# 奶蛙防护（恶搞版）

风雪防护 v2.6.2 的换皮分支。**功能逻辑一行没动**，动的只有图标、配色、文案和一个抬头。

- 包名 `com.naiwa.guard`，可以与正式版 `com.fengxue.guard` 同时安装
- 版本号同为 versionCode 68 / versionName 2.6.2
- 用同一张证书签名（`tools/fengxue.keystore`），所以风雪认得它：v2.6.2 起按证书判定同源，
  同签名的构建分数钳到 20、等级固定「工具」，自动处置不碰它，手动仍然可以处置

## 改了什么

| 位置 | 改动 |
|---|---|
| `res/mipmap-xxhdpi/ic_launcher.png` | 换成奶蛙（192×192） |
| `res/drawable-nodpi/naiwa_banner.jpg` | 新增，体检页顶部 16:9 插画（1200×675，约 54 KB） |
| `Ui` 常量 | 蓝白配色 → 暖黄白（BG `#FFF8E6`、ACCENT `#E09B00`、卡片描边 `#EFE0BC`） |
| `MainActivity` 顶部 | 渐变换成奶蛙黄，右侧加 62dp 头像（点一下有台词） |
| 文案 | 查杀→抓蛙、防护→守门、急救→急救、系统体检→奶蛙体检、安全报告→抓蛙报告、签名核验→验明正身、网络诊断→断线体检、事件日志→案发记录 |
| `A11yOverlay` | 处置面板三个按钮改成「把它删了 / 先掐它一下 / 先养着它」 |
| `EmergencyActivity` | 抬头改成「急救模式：先把屏幕抢回来」 |
| `strings.xml` | app_name 奶蛙防护；无障碍说明前加「奶蛙防护（恶搞版）」，后半段原文不动 |

没改的：引擎、规则、DNS 过滤、无障碍逻辑、shell 调用、自保脚本、权限清单——全部与正式版一致。

## 构建

和正式版同一条链（无 Gradle，aapt2 + javac + d8 + 手写打包）：

```
$env:Path = $env:JAVA_HOME + "bin;" + $env:Path
& "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -ExecutionPolicy Bypass -File .\build.ps1
```

产物 `dist/奶蛙防护-v2.6.2.apk`（287719 字节，MD5 `A75A3A1E6B560E503BFB158D1E7E6F81`）。

## 实测到哪一步

在 `emulator-5554`（Android 14，1080×2400）上装机并截图确认：

- 主界面：黄底标题栏 + 头像 + 六个 tab（抓蛙/守门/权限/工具/急救/体检）正常显示
- 体检页：横幅按 FIT_CENTER 完整显示奶蛙全身，卡片与按钮正常

**没有实测**：各按钮的实际功能（查杀、DNS、shell 处置、无障碍面板）——它们与正式版同一份代码，
正式版已经实测过，这边只验证了渲染。音量键三连按急救入口同样没在本版单独试。

## 素材

`assets_src/` 里是生成原图（icon_raw.png / banner_raw.png / banner2.png），
`tools/icon_raw.png` 是正式版早期遗留，与本版无关。
