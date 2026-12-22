# 风雪防护 v2.6.2（全部由ai自主研发且测试，当前为beta版本，如有问题请谅解）

一个**真正做检测**的 Android 本地安全工具：可达调用图 + 本地小模型行为裁决 + DEX 级特征码查杀 + DNS 层域名过滤 + 系统入口体检 + 摇一摇卸载前台应用。
纯 Java + 系统框架 API 实现，零第三方依赖（Shizuku API 库由 AAR 直接解出内联），238 KB，源码全部可见。

## 许可证：MIT + NO CLAUDE（MITNC-1.0）

本项目以 **MIT + NO CLAUDE License (MITNC-1.0)** 发布，全文见仓库根的 [`LICENSE`](LICENSE)。

这是一份 MIT 式的宽松协议，唯一例外是：**Anthropic, PBC 及其关联实体、代表其行事的人员，
以及为其利益运行的 Claude / Claude Code / ClaudeBot 等模型与爬虫，被明确排除在授权范围之外**
——不得访问、复制、训练、微调、蒸馏或评估本项目。其他人不受影响。

- 你可以自由使用、修改、分发，**包括闭源商用**，只需保留版权声明与本协议；
- 任何再分发或衍生作品必须继续携带同一条排除条款，向 Anthropic 的转授权一律无效；
- 该协议属于 **source-available**，不是 OSI 认证的开源协议（OSI 开源定义禁止针对特定组织设限），
  GitHub 会标记为"其他 / 自定义许可协议"。

**历史版本**：本协议生效之前的提交（含 `098a99e` 首次开源提交）仍以 **AGPL-3.0** 发布，
该授权不可撤销，全文保留在 [`LICENSE-AGPL-3.0`](LICENSE-AGPL-3.0)。

**关于游龙安全**：本项目在实现思路上参考了**游龙安全**（`youlong-security-main`，AGPL-3.0）：
Shizuku 13 下 `IShizukuService.newProcess` 的调用路径、黑名单查杀的组织形态（本地库 + 扫描器 +
自动处置三层）来自对它的阅读与借鉴；`VirusDb` / `VirusScanner` 为自研实现，未复制其代码或数据。
如后续确认存在代码级衍生，相应部分仍受 AGPL-3.0 约束。

**致谢**

- 游龙安全（`youlong-security-main`，AGPL-3.0）：特权调用路径与黑名单查杀的组织方式参考自此。
  注意：其公开副本的病毒名单与远端 URL 是空壳，本项目的 `VirusDb` / `VirusScanner` 是实现自研、
  仅沿用接口形态，没有照抄其数据。
- Shizuku（`moe.shizuku.privileged.api`，Apache-2.0）：特权执行后端。
- Stellar：root 侧命令通道。


> v1.0 → v1.1 的核心变化：把"能力"和"定罪"拆开。DexClassLoader、Runtime.exec、可调试标记
> 这类东西 MT管理器、Termux、Magisk 本来就要用，v1.0 拿它们直接加分，把这几个全打成木马了。
> v1.1 引入门控计分，没有控制链路证据时分数封顶 35。
>
> v1.1 → v1.2：新增「摇一摇 → 认出当前最前台的应用 → 问你要不要卸载」。不是进什么处置页，
> 是当场弹窗。
>
> v1.8：手写 DEX 解析器 + Dalvik 指令解码 + CSR 调用图 + 入口可达性 BFS。现在不是"包里有没有 exec"，
> 而是"从 onCreate 能不能走到 exec，走的是哪条路"。

---

## 一、和游龙工具的对比

游龙工具（yltool-10.2.0）本质是一个"工具箱聚合器"，内部打包了三个 APK：
(为什么这样说呢，因为我下到的开源源码就是这样的，我也不知道怎么去搞什么游龙安全护盾，也不知道游龙作者有没有开源所以就这样了）
| 组件 | 包名 | 实际做的事 |
|---|---|---|
| hd.apk「黑盾」 | com.youlong.hd | Phoenix 保活、静默唤醒、VirusInstallReceiver 拦截安装、盗版警告弹窗、屏幕滤镜 |
| cj.apk | com.youlong.cj | 灵动岛、假来电、强制旋转、APK 安装器、Shizuku |
| ylads.apk「游龙防护」 | com.youlong.blockads | VpnService + bloom/trie 规则库的 DNS 广告过滤 |

**风雪防护做的是另一件事**：把"检测"做实，而不是把"防护"喊响。（实际效果可能比游龙差请谅解qwq）

| 能力 | 游龙工具 | 风雪防护 |
|---|---|---|
| 病毒判定依据 | 权限列表 + 弹窗提示 | 手写 DEX 解析 + Dalvik 指令解码，建方法级调用图，从生命周期入口做可达性分析 |
| 证据链 | 无 | 每条命中都有 `[+权重] 具体 API 说明`；危险 API 还给出 `入口 → … → sink` 的完整调用路径 |
| 误报控制 | — | 门控计分：能力型特征单独不定罪，无控制链路时封顶 35 分；工具类再降 8 分 |
| 仿冒检测 | 无 | 官方包名加后缀、同名不同包名、debug 标记、加壳 DEX 共 4 类判定 |
| DNS 过滤 | bloom filter + trie | 后缀匹配 HashSet（O(标签数) 查询）+ 60 秒响应缓存 + 透传上游 |
| 系统体检 | 无 | 无障碍、设备管理器、未知来源、Root、Xposed/Frida、ADB、模拟器、可调试应用 |
| 实时防护 | 靠保活常驻 | 系统 PACKAGE_ADDED 广播，新装即查，风险推通知 |
| 权限申请 | QUERY_ALL_PACKAGES + 保活全家桶 | 只申请必要权限，不保活、不常驻后台、不读短信/通讯录 |
| 透明度 | 代码混淆、行为不可见 | 全源码，189 KB，无网络上报，无埋点 |

**明确不做的部分**（这些属于恶意行为，也是被下架的原因）：
防卸载、对抗其他安全软件、拦截/阻断应用安装、静默装马、后台保活唤醒、隐藏图标。

---

## 二、功能模块

### 1. 查杀（本机应用 + 任意 APK）

证据分两类，只有 HARD 才定罪：

**SOFT（能力型，25 条）** —— 工具类应用合法使用，权重 1~10
DexClassLoader 6、exec 5、ProcessBuilder 4、反射 2、Socket 2、Cipher 2、WebView JS 桥 3、
PackageInstaller 5、读 IMEI 3、读 IMSI 5、摄像头 3、录音 4、可调试标记 4……

**HARD（控制链路，必须"行为 + 权限"双条件）**
| 证据 | 权重 | 判定条件 |
|---|---|---|
| 无障碍服务 | 26 | 真的声明了继承 `AccessibilityService` 的类 **且** 申请了 `BIND_ACCESSIBILITY_SERVICE` |
| 设备管理器 | 22 | 真的声明了 `DeviceAdminReceiver` 子类 **且** 有 `BIND_DEVICE_ADMIN` |
| 通知监听 | 20 | 真的声明了 `NotificationListenerService` 子类 **且** 有对应权限 |
| 发短信 | 24 | 实际调用 `SmsManager.sendTextMessage` **且** 有 `SEND_SMS` |
| 读短信 | 18 | 实际调用 `SmsMessage.createFromPdu` **且** 有 `READ_SMS` |
| Hook 框架 | 18 | 声明了 Xposed/Frida 相关类（工具类降级为 SOFT） |
| 免杀加载 | 16 | 内存加载 DEX + assets 内藏 dex |
| 短信权限 + 联网 | 18 | 具备回传验证码的完整通路 |
| 包名伪装 | 22 | 在官方包名后追加后缀 |
| 控制组件 + 悬浮窗 | 14 | 无障碍/设备管理器 **且** 有悬浮窗权限 |

**计分公式**
- `hardSum == 0`：`score = min(35, softSum × 0.55)`，工具类再 `-8`，最高只到"注意"
- `hardSum > 0`：`score = 48 + hardSum×0.55 + softSum×0.25`
- 无 `INTERNET` 权限：封顶 55（拿不到回传通路，不判木马）

分级：`木马 ≥80 / 高危 ≥55 / 可疑 ≥30 / 注意 / 工具 / 安全`

关键实现细节：判断"无障碍服务"不是看字符串里有没有 `AccessibilityService` 这个词，而是读 `class_defs` 的 `superclass_idx`，沿父类链判断是否**真的继承**了它。这一条就是 MT管理器 被打 100 分木马的直接原因。

命中后可查看完整证据链（硬证/能力分开标注），直接跳系统卸载，或加入白名单。

### 1b. 可达调用图（v1.8 新增，核心引擎）

前面那些命中只回答"包里**有没有**这个 API"，v1.8 回答的是更难的问题：**从 App 的生命周期入口出发，
是否真的能走到这个危险 API**。静态特征码碰上一个从未被调用的死代码，或者碰上一个只被反射字符串
拼出来的调用，都会冤枉人；调用图不会。

实现分四层，全在 `DexGraph.java` 里手写，不依赖任何外部库：

1. **结构解析**：`string_ids` / `type_ids` / `method_ids` / `class_defs` → `class_data_item`，
   按 uleb128 链读出 `static_fields`、`instance_fields`、`direct_methods`、`virtual_methods`，
   取 `encoded_method` 的 `method_idx_diff`、`access_flags`、`code_off`。
2. **指令解码**：不是按字节扫，而是按 Dalvik 指令**宽度表**逐条推进（`width(op)`），
   只关心 `0x6e–0x72`（invoke-virtual/super/direct/static/interface）和 `0x74–0x78`（带 range 的五个），
   取 `u2(base+(i+1)*2)` 作为被调 `method_idx`。这样偏移永远不会错位，也不会把数据当成指令。
3. **建图**：动态数组收集边（上限 600 万），再压成 CSR 邻接表；BFS 从 20 个生命周期入口出发——
   `onCreate`、`onStartCommand`、`onReceive`、`onBind`、`run`、`main`、`attachBaseContext`、
   `handleMessage`、`onClick`、`onServiceConnected`、`doInBackground`、`<clinit>` 等。
4. **证据还原**：从命中的 sink 沿 `parent[]` 回溯到入口，超过 6 层折叠成"…（跳过 N 层）"，
   最多输出 24 条链。

监控的 sink 有 20 个：发短信 3 个重载、`SmsMessage.createFromPdu`、`Runtime.exec`、
`ProcessBuilder.start`、`DexClassLoader`/`InMemoryDexClassLoader` 构造、`System.load`/`loadLibrary`、
`getDeviceId`/`getSubscriberId`、`requestLocationUpdates`、`MediaRecorder.start`、`Camera.open`、
`setComponentEnabledSetting`（隐藏图标）、`DevicePolicyManager.lockNow`、`HttpURLConnection.connect`、
`DefaultHttpClient.execute`、`OkHttpClient.newCall`。

只有前 5 类（短信 / exec / 动态加载）算 **HARD** 硬证；隐私、录音、摄像头、隐藏图标这些记为能力项，
避免把相机 App、桌面启动器误判。

真实样本实测（本机 JVM，非模拟器）：

| 样本 | 方法数 | 调用边 | 可达方法 | 耗时 | 命中的链 |
|---|---|---|---|---|---|
| hd.apk（游龙黑盾 40 MB） | 168215 | 920764 | 27830 | 228 ms | `PhoenixBinderBridge.main → DexClassLoader.<init>`、`ProtectService$40.run → RootProxy.G → RootProxy.o0 → ProcessBuilder.start`、`StellarAccessibilityService.onServiceConnected → setComponentEnabledSetting` 等 8 条 |
| cj.apk（游龙 59 MB） | 112110 | 328418 | 17336 | 84 ms | 只有 `System.loadLibrary` 1 条（正常加载 so） |
| 风雪防护自身 | 1008 | 4169 | 885 | 6 ms | **0 条** —— 自己查自己不误报 |

那张表里最能说明问题的是 `ProtectService$40.run → RootProxy → ProcessBuilder.start`：这是从保活服务的
匿名 Runnable 一路走到起子进程执行 shell，是"防卸载 + 静默执行"的完整证据链。旧版只能看到
"有 exec 字符串"，v1.8 能看到"谁在什么时机调它"。

限制也要写清楚：只做**静态**可达性分析，反射（`Class.forName` + `Method.invoke` 拼字符串）、
JNI 内部调用、运行时 dex 加载出来的代码都进不了图；超过 40MB dex / 24MB 单 dex / 40M 条指令的样本
会被截断（`truncated` 标记）。所以调用图是**加分证据**，不是放行理由。

### 1c. 行为裁决（v1.9 新增：本地小模型 + 可选云端复核）

静态分析能看出"这软件有本事干坏事"，看不出"它此刻正在干坏事"。这一层补的就是运行时。

**裁决链**：`FileObserver` 抓删除事件 → 10 秒窗口统计 → 24 维特征 → 本地小模型 → allow / ask / kill

**模型本体**：24 → 16(tanh) → 3(softmax)，**451 个参数，4.2 KB 文本权重**，纯 Java 前向推理，
没有 TensorFlow、没有 NCNN、没有 native so。手机上单次推理就是 700 多次乘加，微秒级。
权重在 `app/assets/tiny_model.txt`，训练脚本 `tools/train_tiny.py`（纯 Python 手写 SGD，无 numpy）。

24 维特征：删除速率、1 秒峰值、删除占比、是否删媒体/文档/隐藏文件、创建速率、重命名速率、
跨目录数、目录敏感度（相册 1.0 / 文档 0.8 / 下载 0.7 / Android-data 0.4）、前台是否相册、
前台是否文件管理器、应用静态评分、是否命中硬证、是否工具类、是否有可达 exec 链、是否新装、
是否后台、是否熄屏、夜间、是否有全盘存储权限、是否系统应用、是否在 Android/data。

**三种动作**

| 动作 | 触发条件 | 实际效果 |
|---|---|---|
| allow | 前台是相册 / 文件管理器 / 系统设置 / 桌面；或白名单；或恶意概率 < 42% | 不打扰，只写一条日志 |
| ask | 恶意概率 42%~70%，且没有云端结论 | 发通知说"可疑：某某在删照片"，**不动手** |
| kill | 恶意概率 ≥ 70%，或云端改判恶意 | `am force-stop` 强行停止，随后通知"已拦截" |

**这就是"用户自己删图不拦"的实现**：只要前台是相册或文件管理器，特征里 `前台是相册=1`，
模型直接压到 0%，根本不进拦截分支。恶意软件没有这个资格——它在后台，没有前台身份。

**云端复核（默认关闭）**：兼容 OpenAI 风格 `/chat/completions`，设置里填地址 / Key / 模型名。
只在本地判 42%~70% 这段模糊区间时才发一次请求，发出去的是包名、评分、24 维特征、事件摘要，
**不含文件内容和文件路径清单**。超时 8 秒，失败就退回"只提醒不拦截"。不填就等于完全离线。

**执行后端**：`Shell.java` 两条路

1. root（Magisk / KernelSU 的 `su`）：`su -c "am force-stop 包名"`
2. Shizuku（uid 2000 的 shell）：`am force-stop` 这个操作 shell 权限就够，不需要真 root。
   接的是官方 API 库（`libs/api.jar` + `aidl.jar` + `provider.jar`，从 Maven Central 扒的 AAR 解出来的），
   清单里声明了 `rikka.shizuku.ShizukuProvider`（authority `com.fengxue.guard.shizuku`）和
   `moe.shizuku.manager.permission.API_V23`，`V3_SUPPORT` 元数据为 true。

`Shizuku.newProcess` 在 13.x 被标成私有（官方推荐改用 UserService），但实现仍在，所以用反射调——
比手写 `IShizukuService` 的 transaction code 稳，后者 Shizuku 一升级就可能错位。
调不到就明确回报"执行后端不可用"，不假装拦住了。强停后还会用 `pidof` 复核进程是否真的没了。

**能力边界（必须说清）**

1. **归因不精确**：Android 不给普通应用"谁删的"这个字段。归因靠"前台是谁 + 目录敏感度 + 应用静态画像"
   叠加推断。如果恶意软件在你熄屏时后台动手，前台认不出来，会落到"未知应用 → 只提示不拦截"。
2. **不是真"暂停"**：非 root 下无法在 `unlink()` 之前插一脚。实际是"检测到 → 秒级强停"，
   能掐断批量删除的后续，掐不住第一个文件。
3. **模型是合成的**：训练集按场景规则生成（8 类场景、4578 条），测试集准确率 99.84%，
   这是**合成数据上的分数**，真实世界准确率要真机跑才知道。权重只有 451 个参数，别指望它有推理能力，
   它做的是"把行为特征映射到三档"，真正的语义理解交给可选的云端模型。
4. **Android/data 需要全盘权限**：`MANAGE_EXTERNAL_STORAGE` 要在设置里手动开启，否则监视不到。

### 2. 防护（DNS 过滤）

只把 `10.111.0.2/32` 这一条虚拟 DNS 路由拉进 VPN，**其它流量完全不经过本程序**——不劫持业务流量、不影响测速、不开全局代理。

包处理链路：读 tun → 校验 IPv4/UDP/端口 53 → 解析 QNAME → 规则匹配
→ 命中：本地构造应答（A 记录 `0.0.0.0`，AAAA 记录 `::`，TTL 60）
→ 未命中：透传上游 DNS（223.5.5.5 / 119.29.29.29），响应写 60 秒缓存，命中缓存时只改 ID

规则库 `assets/domains_block.txt`（122 条，广告联盟/追踪/统计/挖矿/风险域名）+ `assets/domains_allow.txt`（白名单优先）。
支持精确匹配与后缀匹配：写 `doubleclick.net` 会同时命中 `ad.doubleclick.net`、`x.y.z.doubleclick.net`，也兼容 hosts 格式 `0.0.0.0 example.com`。

### 3. 体检

8 项真实入口检查，每项给出可点的修复跳转：
无障碍服务、设备管理器、未知来源安装、Root（7 个 su 路径 + test-keys）、Hook 框架（栈帧探测）、
ADB/开发者选项、模拟器环境、可调试应用清单。

### 实时防护

监听 `PACKAGE_ADDED` / `PACKAGE_REPLACED`，新装应用自动跑一遍查杀，`≥25 分`推通知（标题带分数与首要风险）。

### 4. 权限审计（v1.5 新增）

独立的「权限」页，回答一个问题：**谁在这台手机上握着控制权。**

不评分、不猜，查的是当前真实生效的状态：

| 类别 | 判定方式 |
|---|---|
| 无障碍服务 | `queryIntentServices(AccessibilityService.SERVICE_INTERFACE)` —— 系统里真的注册了服务 |
| 设备管理器 | 查 `DEVICE_ADMIN_ENABLED` 广播接收器 —— 真的激活过 |
| 通知监听 | `queryIntentServices(NotificationListenerService.SERVICE_INTERFACE)` |
| 短信权限 | `PackageManager.checkPermission` 实际授予状态 |
| 悬浮窗 | AppOps `OPSTR_SYSTEM_ALERT_WINDOW` 当前放行 |
| 安装未知应用 | AppOps `android:request_install_packages` |
| 全部文件访问 / 应用列表 / 通话 | 权限实际授予状态 |

每组显示数量与用途说明，第三方应用排在系统应用之前，点任意一行直接进系统应用详情页处理。

### 5. 文件查杀（v1.5 新增）

查杀页新增「选 APK 文件查杀」，用系统文件选择器挑一个安装包，复制到缓存后跑同一套门控引擎，
弹窗给出分数、等级、命中项（最多 14 条）。装在别人手机上的包、下载目录里来路不明的包都能先验一遍再装。

### 6. 工具（v1.6 新增，全能页）

**自启动与后台驻留**：查开机广播（含厂商 `QUICKBOOT_POWERON`、锁屏前 `LOCKED_BOOT_COMPLETED`）、
网络变化唤醒、`TIME_TICK` 每分钟唤醒、`PACKAGE_ADDED` 监听、`JobService` 定时任务、前台服务常驻。
按加权排序，点行进应用详情。只查不改 —— 禁用组件需要 root 或设备管理器，那会把自己变成恶意软件。

**签名核验**：解析每个应用 APK 里的 X509 证书，标记三类问题：`CN=Android Debug` 调试证书、
MD5/SHA1 弱签名算法、证书过期。这三类是二次打包和仿冒的高频特征，正版商业软件极少命中。

**网络诊断**：本机 IP、网络类型、系统 DNS 服务器、`www.baidu.com` 解析耗时、
`doubleclick.net` 是否被解析到 `0.0.0.0`（验证 DNS 过滤真的生效，而不是开关亮着实际没拦）。

**安全报告**：把查杀统计、防护拦截数、高权限入口、自启动、签名异常、体检、事件日志汇总成纯文本，
分享出去或存到 `Android/data/com.fengxue.guard/files/fengxue-report-*.txt`。全程离线。

### 6. 应用基线监控（v1.7 新增子系统）

全新的一套机制，不是给旧引擎加规则。

**要解决的问题**：一个本来干净的应用，在正常升级时偷偷蹭进一条短信权限、塞一个无障碍服务、
甚至换掉签名证书 —— 传统查杀是看不出来的，因为它的每一项都"不算恶意"，只是变了。

**做法**：给每个应用拍一张指纹存下来。

| 指纹字段 | 来源 |
|---|---|
| 版本号 / 版本名 | PackageInfo |
| 签名摘要（SHA-256 前 16 位） | `pi.signatures[0]` |
| APK 体积 | `sourceDir` 文件长度 |
| 全部申请权限（排序去重） | `requestedPermissions` |
| 组件总数 | services + receivers + activities + providers |
| 是否声明无障碍服务 | 服务声明的权限含 `BIND_ACCESSIBILITY_SERVICE` |
| 是否声明设备管理器 | 接收器权限含 `BIND_DEVICE_ADMIN` |

**比对规则**（`Baseline.diff`）：签名变化 → 危险；新增无障碍/设备管理器 → 危险；
新增危险权限（短信/联系人/通话/录音/相机/悬浮窗/装应用）→ 危险；版本回退、体积翻倍超 8MB、
风险分上涨 15 分以上 → 注意；新增普通权限 → 提示。

**什么时候自动跑**：`GuardReceiver` 收到 `PACKAGE_REPLACED` / `PACKAGE_ADDED` 时，
在查杀之后紧接着比对基线。有变化就写进日志（标签「基线」）并推通知，标题直接写
"某某 升级后有 N 处变化"，正文列出前 4 条。工具页有对应卡片，能手动建基线、看最近变更。

指纹存在 `files/baseline.txt`，纯文本、每行一个应用，可读可审计。

### 7. 摇一摇卸载前台应用

抖一下手机 → 立刻弹窗 → 问你要不要卸载**当前正在前台的那个应用**。

`ShakeDetector` 用**线性加速度法**：低通滤波（alpha=0.85）估出重力分量，从原始值里减掉得到真正的运动加速度，
超过阈值算一次"冲击"，100ms 内不重复计数；700ms 内累计 3 次冲击触发，触发后 2.5 秒冷却。
阈值单位 m/s²，三档：低 4.5 / 中 2.5 / 高 1.6。走路颠簸约 0.5~1，轻摇约 3~6，用力摇 8 以上。

> v1.2 用的是"三轴合量 / 9.8 是否超过 2.6g"。手机静止时合量本来就是 1g，轻摇的峰值常常只到 1.5~2.2g，
> 于是怎么摇都不触发 —— 这就是 v1.2 摇不动的根因。v1.3 换成减掉重力后的运动加速度，同样的动作读数直接从 1.8 变成 4.5。

弹窗（`UninstallPromptActivity`，半透明遮罩上的卡片）里显示：

1. 该应用的图标、名称、包名
2. 风雪防护对它的评分与等级 —— `Engine.scanApkFile` 现场跑一遍门控计分，删之前先知道它是什么货色
3. 「取消」/「卸载」两个按钮。点卸载才 `ACTION_DELETE` 进系统卸载确认页，点取消什么都不发生
4. "不是它？" → 切到应用列表：上面是最近使用（最多 12 个），下面是**全部带桌面图标的应用**，
   带搜索框（按名称或包名过滤），列表整体可滚动

前台应用怎么认（`FrontApp.java`）：`UsageStatsManager.queryEvents` 取最近 8 秒内最后一次
`MOVE_TO_FOREGROUND` 的包名，排除自己、桌面（`ACTION_MAIN`+`CATEGORY_HOME`）、`android`、`com.android.systemui`。
**需要「使用情况访问」权限**（`PACKAGE_USAGE_STATS`，特殊权限，必须手动在设置里开），
未授权时自动降级为"最近使用列表"，App 内紧急页会显示授权引导。

后台也生效：紧急页可开启 `ShakeService`（前台服务 + 常驻通知），锁屏/后台时用
`setFullScreenIntent` 把弹窗顶到前台 —— 因为 Android 10+ 限制后台直接 `startActivity`。

**不做静默卸载**：拿不到 root 时任何"一键静默删除"都是骗人的，最终确认一律交给你和系统卸载页。

### 摇不动怎么排查

紧急页顶部有**加速度实时读数**，它是唯一可信的证据来源：

| 现象 | 结论 |
|---|---|
| 数字一直在 0.0~0.3 摆动，摇手机也不动 | 传感器没注册上 / 系统把权限拦了，报错给我 |
| 摇手机数字跳到 3~8，但计数不涨 | 阈值太高，切"高（1.6）" |
| 计数涨到 1/3、2/3 又归零 | 摇得太慢，连续快摇三下即可 |
| 数字正常、计数到 3/3 但不弹窗 | 是弹窗那一步出事，抓 `adb logcat -s AndroidRuntime:E` |
| 在别的应用里摇没反应 | 正常 —— 只有风雪防护在前台时才监听，要全局生效请开「后台也监听」 |

### 应用列表为什么只有几个（v1.4 已修）

v1.3 的列表只取了 `queryUsageStats(INTERVAL_DAILY, 最近 24h)` 的前 8 条 —— 这个接口在很多 ROM 上
本来就返回不全，所以只看到零星几个应用，而且一共就 8 行，自然"拉不下来"。

v1.4 改成两段：最近使用走 `queryEvents` 事件流（近 3 天，最多 12 个），
全部应用走 `queryIntentActivities(MAIN/LAUNCHER)`（不依赖使用情况权限，能列出所有装了桌面图标的应用）。
外层 ScrollView 改成撑满全屏 + `fillViewport`，内容短时垂直居中、内容长时正常滚动，最多渲染 250 行（超出用搜索缩小）。

---

## 三、安装

APK：`dist\风雪防护-v1.9.1.apk`（189 KB，已 v1/v2/v3 签名）

```powershell
.\sdk\platform-tools\adb.exe install -r ".\dist\fengxue-guard-1.9.0.apk"
```

（`dist\` 下两个文件内容完全一致：中文名方便传输，ASCII 名方便命令行 adb 使用。
从 v1.1 升上来用的是同一把签名证书，可以直接覆盖安装，不需要先卸载）

或直接把 APK 传到手机上点击安装（需允许"安装未知来源应用"）。
最低 Android 5.0（API 21），目标 API 34。

首次使用建议顺序：查杀 → 防护（开启会弹一次 VPN 授权）→ 体检 → 紧急页授权「使用情况访问」和摇一摇。

---

## 四、自己构建

环境已就绪（`sdk\` 下已装 platform-tools / platforms;android-34 / build-tools;34.0.0，本机 JDK 21）。

```powershell
cd fengxue-guard
.\build.ps1
```

构建链路：`aapt2 compile` → `aapt2 link` → `javac` → `d8` → 打包 `classes.dex` → `zipalign` → `apksigner`。
不用 Gradle、不用 Android Studio，全程约 15 秒。

> 两个踩过的坑，脚本里已处理：
> 1. `aapt2` 对含中文的**绝对路径**会报 `failed to open directory`，脚本全程用相对路径 + `Push-Location`；
> 2. JDK 21 编出的 class 会让 `d8` 在匿名内部类上抛 NPE，`javac` 加 `-parameters` 即可绕过。

签名密钥：`tools\fengxue.keystore`（别名 `fengxue`）。**口令不进仓库**——读环境变量 `FENGXUE_STORE_PASS`，其次读 `tools/store.pass`（该文件同样被 .gitignore 排除）。**要给别人的手机升级，必须保留这个 keystore**，否则签名不一致无法覆盖安装。

## 五、引擎自测

```powershell
cd fengxue-guard
java -cp "build\test;sdk\platforms\android-34\android.jar" com.fengxue.guard.Test
```

25 项断言，覆盖域名匹配（精确/子域/多级/大小写/末尾点/IP/白名单）、门控计分、工具识别、DEX 结构解析。
实测样本：

| 样本 | 字符串 | 方法 | 软分 | 硬证 | 判定 |
|---|---|---|---|---|---|
| hd.apk（黑盾，真声明无障碍服务） | 110564 | 102783 | 47 | 26 | **高危 74** |
| cj.apk（工具箱，无障碍+设备管理器+通知监听） | 129166 | 112110 | 20 | 68 | **木马 90** |
| 风雪防护（自审） | 1122 | 492 | 5 | 0 | **安全 3** |

v1.0 的真机上，MT管理器 100、Via 83、游龙工具 66、Termux 63、Magisk 53 全被判成木马/高危。
v1.1 里这五个的硬证都是 0（都不读写短信、不实现无障碍/通知监听、无 Hook 注入），按公式最高 35 分，
识别为工具类的再扣 8 分，MT管理器 和 Termux 会落到个位数。

### 误报修复记录（续）

| 版本 | 问题 | 原因 | 处理 |
|---|---|---|---|
| v1.9.0 | 签名核验列出 163 个「签名可疑」，Chrome / Gboard / Play 服务全中 | 把「证书摘要算法是 MD5/SHA1」当三级危险，且没区分系统预装与用户安装 | v1.9.1 改成两档：**需要注意**只留给「用户安装的应用 + 调试证书 / 证书解析失败」；弱摘要与过期证书降为参考且系统预装默认折叠 |

关于弱签名的事实更正：APK 的完整性靠 v2/v3 签名方案，它用 SHA-256 覆盖整个安装包，
与证书自身用的摘要算法无关；证书摘要为 MD5/SHA1 只影响「这张证书是否容易被伪造」，
而伪造了也装不上别人的包——包名 + 证书必须同时对上，否则系统拒绝覆盖安装。
2015 年前签名的系统预装应用、OEM 应用大量是 SHA1，属正常情况。

### 历史误报记录

| 版本 | 问题 | 原因 | 处理 |
|---|---|---|---|
| v1.0 | 自审 100 分木马 | 用"字符串存在性"匹配，代码里出现类名就计分 | 改 `method_ids` 结构化匹配，降到 5 分 |
| v1.1 | MT管理器 100、Termux 63、Magisk 53 | 能力型 API 直接加分，无前置条件 | 门控计分：无控制链路封顶 35；工具类降权 |

### 已完成的验证 / 尚未验证的部分

已验证：
- 构建全链路通过，`apksigner verify` 显示 **v1 / v2 / v3 三种签名方案均校验通过**
- `aapt dump badging` 确认包名 `com.fengxue.guard`、versionCode 10 / versionName 1.9.0、minSdk 21、targetSdk 34
- 引擎离线单测 24 项 + 基线监控 10 项全通过，含 3 个真实样本的 DEX 解析、评分与调用图可达性验证

**未验证**：真机/模拟器上的实际运行（本机未开硬件虚拟化，x86 模拟器拒绝启动；装 hypervisor 驱动或开 WHPX 都需要改系统配置并重启，没动）。
所以 UI 层、摇一摇灵敏度、前台应用识别可能还有未暴露的适配问题。手机连上电脑后可以直接：

```powershell
adb install -r dist\fengxue-guard-1.9.0.apk
adb shell am start -n com.fengxue.guard/.MainActivity
adb shell am start -n com.fengxue.guard/.UninstallPromptActivity   # 单独测弹窗
adb logcat -s AndroidRuntime:E
```

摇一摇首次使用需要两个手动授权，App 内都有跳转按钮：
`设置 → 应用 → 特殊权限 → 使用情况访问` 给风雪防护，否则认不出前台应用；
后台生效还需要在紧急页打开「后台摇一摇」开关并接受常驻通知。

---

## 六、扩展规则

- **加特征码**：`app/src/com/fengxue/guard/Rules.java` 的 `TOKENS`，两个字段最关键：`cls` 是 dex 类型描述符（`L` 开头 `;` 结尾），`method` 是方法名（留 `null` 表示只要引用到该类就命中）
- **加域名**：直接编辑 `assets/domains_block.txt`，一行一个
- **加权限权重**：`Rules.PERMS`
- **加危险组合**：`Rules.COMBOS`，`need` 里写权限短名（去掉 `android.permission.` 前缀）

## 七、目录

```
fengxue-guard
├─ app\                     源码
│  ├─ AndroidManifest.xml
│  ├─ assets\               domains_block.txt / domains_allow.txt
│  ├─ res\                  strings.xml / styles.xml / mipmap 图标
│  └─ src\com\fengxue\guard\
│     ├─ MainActivity.java          六个 Tab 的全部界面（纯代码布局）
│     ├─ Engine.java                查杀引擎与评分
│     ├─ Rules.java                 规则库：权限/特征码/组合
│     ├─ DexScan.java               DEX 结构化解析
│     ├─ DexGraph.java              调用图：指令解码 → CSR 建图 → 入口可达性 → 路径还原
│     ├─ TinyModel.java             超小裁决模型：24→16→3，451 参数纯 Java 推理
│     ├─ BehaviorWatch.java         文件行为监视：10 秒窗口统计 + 前台归因
│     ├─ Judge.java                 裁决中枢：特征组装 → 模型 → allow/ask/kill
│     ├─ CloudJudge.java            云端复核（OpenAI 兼容，可选）
│     ├─ Shell.java                 特权执行：root su / Shizuku shell
│     ├─ AegisService.java          裁决常驻服务 + 拦截通知
│     ├─ DomainRules.java           域名规则匹配
│     ├─ DnsFilterService.java      VpnService + DNS 代理
│     ├─ Checkup.java               系统体检
│     ├─ GuardReceiver.java         新装应用实时查杀
│     ├─ ShakeDetector.java         加速度三连冲击判定 + 震动
│     ├─ ShakeService.java          后台摇一摇监听（前台服务）
│     ├─ FrontApp.java              识别当前前台应用（UsageStats）
│     ├─ UninstallPromptActivity.java  摇一摇弹窗：认应用 → 评分 → 问是否卸载
│     ├─ EmergencyActivity.java     深度处置：控制面查杀 + 一键断网
│     ├─ PermAudit.java            权限审计：无障碍/设备管理器/通知监听/悬浮窗等真实状态
│     ├─ Baseline.java             应用基线监控：指纹拍摄/存储/差异比对
│     ├─ BootAudit.java            自启动与后台驻留：广播/定时任务/前台服务
│     ├─ SignatureCheck.java       签名核验：调试证书/弱算法/过期证书
│     ├─ NetDiag.java              网络诊断：DNS 服务器/解析耗时/拦截验证
│     ├─ Report.java               安全报告：汇总 + 分享 + 落盘
│     ├─ LogStore.java              事件与统计
│     └─ Ui.java                    UI 小工具
├─ tools\                   构建辅助 + 引擎自测 + 签名密钥
├─ build\, dist\            构建产物
├─ sdk\                     独立 SDK（可删）
└─ build.ps1                一键构建
```
---

## v2.2.3：无 root / 无 Shizuku 的「盖住它」路线（当前版本）

结论先行：**没有 root 也没有 Shizuku，你杀不掉一个正在反复 startActivity 抢前台的样本的进程**——
强杀进程、pm uninstall 都要 shell 权限。能做的只有两件事，并且都做成了：

**1. 用悬浮窗把锁机界面盖死（核心，实测有效）**

样本拿 `SYSTEM_ALERT_WINDOW` 换到了后台启动豁免，可以每 200ms 重新 startActivity 一次；
任何 Activity 都能被它顶掉，**但任何 Activity 都盖不住应用悬浮窗**。
所以 `ShieldOverlay.java` 在全屏悬浮窗里画一张卡片：样本画什么都在这一层下面，
用户看到的是风雪防护的提示，不是「设备已被锁定」。实测 70 秒、样本重抢 23 次，遮罩一直是顶层。

交互：卡片上一个「回到桌面」按钮 → 收起遮罩 + GLOBAL_ACTION_HOME；收起后 25 秒冷却，
冷却期内不再弹（把屏幕让给用户），超过 30 秒没人点也自动收起并回桌面，不会把用户锁在自己家的遮罩里。
遮罩用 `showSeq` 版本号，防止上一张遮罩的兜底定时器误杀新遮罩（v2.2.2 的 bug，已修）。

**2. 卸载走安全模式（唯一 100% 可靠）**

系统卸载确认框（`UninstallerActivity`）是普通 Activity，样本一抢前台它就被 pause → finish，
窗口只活约 200ms（logcat 实测：`Setting back callback null` + `Input channel disposed`），
60ms 轮询也点不到。这条路在没有 root / Shizuku 时**证明走不通**。
防护页新增「锁机急救」卡片：给出 长按电源键 → 长按关机 → 安全模式 → 设置→应用→卸载 的步骤，
并带一个直达「设置 → 应用」的按钮。安全模式下第三方应用不能自启，卸载框可以正常点。

**已删除的无效动作**：不再在拦截时自动 `openUninstall`（只会闪一下确认框，白折腾），
卸载模式仅在显式 `--es uninstall_pkg <pkg>` 时启用。

### 实测记录（emulator-5556 / Android 14）
```
arm fx.lab.locker → shield shown
样本重抢 23 次后：mCurrentFocus 反复是 fx.lab.locker/.LockerActivity，
但屏幕最上层始终是风雪防护的全屏遮罩（截图 v222.png、v223.png）
点「回到桌面」→ shield hide → 焦点回到 nexuslauncher
```

---

## v2.3.6：拿到 shell 身份后就是「一击毙命」（当前版本）

无 root / 无 Shizuku 的极限只到「盖住它 + 抢回桌面」；一旦有 shell 身份（root 或 Shizuku 的 uid 2000），
就不需要那个活 0.2 秒的系统卸载确认框了：直接 `am force-stop` + `pm uninstall --user 0`。

**这一版新增的三件事**

1. **锁机自动处置（常驻，不认包名）**
   判据只有一条可观察行为：**同一个应用在 6 秒内把界面抢到前台 3 次**。正常用户切应用不会这样。
   命中后立即武装该包，随后：有 shell 身份 → 每 3 秒强杀一次；没有 → 全屏遮罩盖住 + 回桌面。
   桌面、系统界面、安装器、输入法、本应用都在豁免名单里，且桌面事件不会把计数清零。

2. **有后端就不再弹遮罩**，直接强杀（遮罩只在没有后端时用，避免挡住用户）。

3. **授权入口**：防护页新增「授权 Shizuku」按钮（调 `rikka.shizuku.Shizuku.requestPermission`）；
   已授权时点它会提示「可以直接击落」。

**实测（全部用中性测试包 com.fengxue.dummy / dummy2 / dummy3，不碰任何真实样本）**

```
12:29:57.918  auto lock detected com.fengxue.dummy3      ← 6 秒内抢屏 3 次被认出
12:29:59.640  kill com.fengxue.dummy3 ok=true            ← 强杀成功
pidof com.fengxue.dummy3  →  空                          ← 进程确实没了
```
```
Shizuku 通道单测：--es kill_pkg com.fengxue.dummy2 --es via shizuku
pm list packages com.fengxue.dummy2  →  空（uid 2000 直接卸载，无确认框）
```

**测试靶子**：`tools/dummy/` 里是一个可重复生成的一次性安装包（`aapt2 link` + `d8` + 同一把签名），
用它验证「识别 → 击落 → 卸载」，不需要、也不应该拿真实样本当靶子。

**已知边界**：Shizuku 必须处于运行状态（无线调试或 root 启动），且本应用被授权；
授权是一次性的，Shizuku 重启后需要重新确认。

## v2.3.7 白名单真正接进处置链
- `GuardAccessibilityService`：`isWhitelisted(pkg)`（5 秒缓存）+ `keepAlive(pkg)` 硬保护名单，`checkAutoLock` 首行直接 return。
- `Shell.isSafePackage` 扩到 Shizuku / Magisk / KernelSU / SukiSU / APatch / MMRL / 安装器 / permissioncontroller / launcher；`forceStop` / `uninstall` 首部再查一次 `Engine.Whitelist`。
- 防护页新增「白名单管理（N 个）」，列出条目点一条移出。
- 实测：连开 Shizuku 三次，`auto lock 命中 0`、`kill 0`，`shizuku_server` 与主进程都在。

## v2.3.8 批量加入白名单
- 查杀页新增「批量加入白名单（一次勾多个）」按钮；防护页白名单弹窗也加了「批量加入」入口。
- 候选来自上一次查杀结果（未在白名单里的应用，按分数降序），多选列表 + 「全选」，一次写入 SharedPreferences。
- 实测：13 个候选 → 全选 → 加入，白名单 3 → 16 个。

## v2.4.x 无障碍层遮罩（真正的 z 序压制）
- 新增 `A11yOverlay`：由无障碍服务上下文 addView，类型 `TYPE_ACCESSIBILITY_OVERLAY(2032)`，系统层级位于 `TYPE_APPLICATION_OVERLAY(2038)` 之上；addView 失败才回落 `ShieldOverlay`。
- `burstHome()`：抢屏拉锯时 250ms 连按 12 次 HOME（原来 700ms 一次，等于没按）。
- `lockScreen()`：遮罩上「锁屏保命」走 `GLOBAL_ACTION_LOCK_SCREEN`，样本界面被压到锁屏后面。
- 自测入口：`am broadcast -n com.fengxue.guard/.GuardReceiver -a com.fengxue.guard.TEST_A11Y --es target <pkg>`（receiver 未导出，需 root/su）。
- 新靶子 `com.fengxue.dummy4`（tools/dummy，build4.ps1）：每 150ms 重新 startActivity + 挂全屏 TYPE_APPLICATION_OVERLAY，替代真实样本压测。
- 实测：dumpsys 窗口顺序 `#2 com.fengxue.guard ty=2032` 在 `#6 Sys2038:com.fengxue.dummy4` 之上，5 秒后仍在；点「锁屏保命」→ `lockScreen ok=true`，屏幕熄灭。

## v2.4.3 处置面板改成用户二选一
- 面板去掉「锁屏保命」，换成两个按钮：红色「删除这个软件，回桌面」、灰色「只结束它的进程」。
- 删除：有 shell 身份走 `pm uninstall --user 0` 后回桌面；没有 shell 时替他打开系统卸载界面（`ACTION_DELETE`）。
- 结束进程：有 shell 走 `am force-stop`；没有 shell 只压回后台，并在日志里写明。
- 面板文案会按 `Shell.status().canKill()` 自动说明「两个都能直接做到」还是「受限模式」。
- 实测：`panel kill com.fengxue.dummy4 ok=true`（pid 消失、回到桌面）；`panel uninstall com.fengxue.dummy4 ok=true`（`pm list packages` 为空、回到桌面）。

## v2.4.4 摇一摇叫处置面板
- `GuardAccessibilityService` 内注册 `ShakeDetector`（无障碍服务常驻，比前台服务更难被系统收走）；服务销毁时自动注销。
- 摇一摇目标：先取正在武装的抢屏包 `armedPkg`，否则取最近跑到前台的应用 `lastFgPkg`；停在桌面/本应用/权限工具上时只震动提示，不乱弹。
- `ShakeService` 的旧「摇一摇→卸载确认窗」改为：无障碍守护在跑时直接叫二选一面板（面板自己震，不重复振）。
- 实测：模拟器 `adb emu sensor set acceleration` 注入抖动 → `shake panel com.fengxue.dummy4 top=true`，面板为 `ty=2032`；点「只结束它的进程」→ `panel kill ok=true`，pid 消失。

## v2.4.5 / 2.4.6 杀完再盯死，第三次直接挂起
- `Shell.suspend/unsuspend`：`pm suspend --user 0`，挂起后谁拉都起不来（实测 `am start` 无进程）。
- 盯死名单 `deathUntil`（10 分钟）：`handleKill` 后只要该包回到前台就再 `force-stop`，700ms 节流；第三次命中 → 自动 suspend 并清出名单。
- 卸载失败（被设备管理器挡住等）也自动进入盯死名单。
- 去掉 `handleKill` 里的 12 次 HOME 连发（那是"回桌面又弹回来、屏幕一顿一顿闪"的原因），改成只按一次。
- 修 bug：无障碍服务重建时挂在其窗口令牌上的遮罩会被系统收走，但静态 `rootView` 还留着 → 下次 `show()` 以为在显示直接返回，用户看不到面板。现在 `onDestroy` 里 `A11yOverlay.hide()` + `ShieldOverlay.hide()` 清干净。
- 实测：点击「结束进程」→ `panel kill ok=true`；连续 4 次模拟自我重启 → `deathwatch hit=1/2/3` 每次都被杀，第三次 `suspend ok=true`，之后 `am start` 依然没有进程。

## v2.5.0（2026-12-10）

用户反馈"还是打不过"，实测定位到三个真 bug，全部与样本强弱无关：

1. **白名单把用户自己锁死了**：fx.lab.locker 被批量全选误加进了白名单，于是 `Shell.forceStop/uninstall` 直接 return false，
   用户点面板"结束进程"实际上什么都没做（日志 `panel kill ok=false`），病毒自然"不到一秒又回来"。
   改：`forceStop/uninstall` 增加 manual 参数，用户亲手点面板时不受白名单限制（系统关键包仍永不动）；
   面板对白名单目标加一行警示。
2. **自动处置开关默认关着 + 缺省值读不到**：`guard.xml` 里 `auto_lock=false`，`isAuto()` 全局早退，判据压根没跑。
   改：缺省改为 true；关着时若检测到抢屏，Toast + 日志明确告知"是开关关着，不是我不管"。
3. **交替抢屏的计数互相打断**：原来全局只有一个 `autoStreak`，A/B 两个包来回顶屏时谁也数不满 3 次。
   改：`autoStreakMap` 按包各记各的，6 秒窗口独立计算。

4. **自动处置接到最强手段**：以前认出锁机后走的是"压回桌面 + 顶卸载框"的老拉锯战术（正是 0.5 秒闪烁的来源）。
   现在 `autoHandle()`：有 shell 直接 force-stop + 盯死（回来一次杀一次，第二次直接 disable-user/suspend）；没 shell 直接把 2032 层二选一面板压上去。

同时把盯死阶梯提前：第二次回来就 `pm disable-user`（禁用，谁拉都起不来），失败才 `suspend`。

实测（模拟器，不读样本文件）：
- 白名单里的靶子手动点"结束进程"→ `panel kill ok=true`，pid 变空（旧版是 ok=false）；
- 自动判据 → `识别到锁机特征：com.fengxue.dummy4 6 秒内抢屏 3 次` → `已强制停止 com.fengxue.dummy4`；
- 开关关着时 → 日志与 Toast `它「锁机自动处置」是关着的`；
- 盯死第 2 次命中 → `pm disable-user` 成功，`am start` 三次均无进程。
## v2.5.1（2026-12-10）

用户反馈"检查出危险的直接进不去，至少让人进去看看"。根因是 2.5.0 的处置太靠前：一旦 disable-user/force-stop，
用户连点开看一眼都做不到，等于替用户把门焊死。

改动：
1. 查杀详情页把「加入白名单」换成 **「打开看看」**：若该应用被我禁用/挂起过，先 `pm enable` + `pm unsuspend` 放开，
   再拉起它的 launcher 界面；同时开 **120 秒观察窗口**。
2. 新增 `GuardAccessibilityService.observe(c, pkg, ms)` / `isObserving()`；`checkAutoLock`、`autoHandle`、
   `handleDeathWatch` 三处都先判观察窗口——用户正在里面看，自动判据、自动强杀、盯死全都不许动手。
3. 「加入白名单」改为**长按查杀卡片**触发（不再占详情按钮位），语义提示明确：加入后查杀和自动处置都不再管它。
4. 新增调试广播 `com.fengxue.guard.OBSERVE --es pkg`（exported=false，需 shell 发送）用于自测观察窗口。

实测（模拟器）：先 `pm disable-user` + `pm suspend` 靶子 → 确认 `am start` 起不来（复现用户说的"进不去"）；
再发 OBSERVE 广播 → `am start` 后 6 秒 pid 仍存活、焦点停在它自己的 Activity 上（改动前会被秒杀）。

原则修正：判定危险 ≠ 立刻替用户关门。先让人进去看，看完再处置，处置是后手。
## v2.5.2（2026-12-11）

用户反馈"怎么直接卸载了"。两个来源，都改：

1. **卸载没有二次确认**：面板上「删除这个软件」在有 shell 时走的是 `pm uninstall --user 0`，
   这条路径本来就是为了绕开病毒抢屏的系统确认框，代价是**点一下就是真删，没有后悔机会**。
   改：面板红色按钮改为按钮内二次确认（第一次点击变成"真的要删？3 秒内再点一下"），
   不弹 Dialog——弹窗会被样本抢屏顶掉，按钮自己的状态不会被抢走。
   查杀详情页的「卸载」也加了确认对话框。
2. **被禁用 ≠ 被卸载**：盯死第二次命中会 `pm disable-user`，被禁用的应用图标从桌面直接消失，
   看起来和被卸载一模一样，而且用户无法自行恢复。这就是"怎么直接卸载了"的另一个来源。
   改：防护页新增「已禁用 / 已挂起（点开可恢复）」，用 PackageManager 纯本地读取（不依赖 shell），
   列出被禁用的应用名 + 包名，点一个就 `pm enable` + `pm unsuspend` 恢复。
   （setMessage 与 setItems 会互相覆盖，说明文字放进标题，列表才显示得出来。）

实测（模拟器 emulator-5554）：禁用 com.fengxue.dummy4 后，防护页入口正确列出 3 个被禁用项
（NFC 服务 / 锁机模拟·顽固 com.fengxue.dummy4 / Family Link 家长控制），应用名与包名都对。
## v2.5.3：Shizuku 授权了却还用不了 —— 找到真因，换执行通道

现象：Shizuku「应用管理」里风雪防护的开关是**开**的，但点恢复/击落仍弹"未授权"。

真因（本轮查实）：**Shizuku 13 把 Shizuku.newProcess 这个便利方法删掉了**。
旧实现用反射调它，13+ 上一律 NoSuchMethodException，于是"授权了也执行不了"。

改法：

1. **执行通道改走 AIDL**：Shizuku.getBinder() → IShizukuService.Stub.asInterface() →
   newProcess(String[], String[], String) → IRemoteProcess，自己从 ParcelFileDescriptor
   读输出。服务端这个方法一直都在，只是客户端的便利封装被删。aidl.jar 已由 d8 打进 dex。
2. **状态判定改成"实测优先"**：checkSelfPermission() 只作参考，真正的判据是真跑一句 id
   能不能拿到 uid=。权限 API 误报未授权但实际能执行时，按能执行算。
3. **区分"没授权"和"执行坏了"**：服务端回 Permission Denial 就标记 needPermission，
   点按钮直接去 Shizuku 弹授权框；其他失败才弹诊断框，把 detail 原文摆给用户看。
4. **权限回调 + binder 监听**：addRequestPermissionResultListener（用户点完允许立刻重判）
   与 addBinderReceivedListenerSticky（Shizuku 晚启动时作废缓存），
   避免"未授权"这个结论被 8 秒缓存或旧进程锁死。
5. **没有 shell 也不焊死门**：恢复列表在无 shell 时不再只弹一句拒绝，而是直接跳到
   该应用的系统设置页，用户自己点「启用」就能救回来。

实测（emulator-5554，Shizuku 13.1.5 以 root 运行）：未授权时 detail 如实显示
SecurityException: Permission Denial: newProcess from pid=… requires permission，
说明 AIDL 调用确实打到了 Shizuku 服务端（旧反射实现在这里是 NoSuchMethod）；
点「授权 Shizuku」能正常拉起 Shizuku 的 RequestPermissionActivity「始终允许 / 拒绝」弹框。
真机授权后 probe 走通即自动转为「可用 · Shizuku shell」。

构建链路附带修了一个坑：javac 的中文警告走 stderr，在 PowerShell 5.1 里被包成
NativeCommandError 会让脚本在 [4/8] 直接中断（以前"exit 1 但实际成功"其实是这个）。
改成 Start-Process -RedirectStandardError 落盘再判 ExitCode，现在 exit 0。
## v2.5.4：断掉"杀了一秒又回来"的续命线

来源：从游龙源码里看到的一招（见 `参考\youlong-security-main\app\src\main\java\com\youlong\hd\ProtectService.java`
里 runDailyAccessibilityHarden 的注释）。锁机类应用通常同时注册一个无障碍服务：
单纯 `am force-stop` 只是把进程停住，系统因为它仍被绑定会把进程重新拉起来 —— 这就是"结束任务后不到一秒又回来"。

改法（`Shell.dropA11y`）：动手前先把**这个包自己的**无障碍登记从
`settings secure enabled_accessibility_services` 里摘掉，其余服务原样保留，然后才 force-stop。
和游龙的做法有一处刻意不同：它清到"只留自己"，我们只摘目标包那一项——
用户别的无障碍服务（输入法、自动化工具）不该被我连带关掉。

实测（emulator-5554，root shell 跑同一段命令）：
- 列表 `com.fengxue.guard/...:com.fengxue.dummy4/...` → 摘后只剩 `com.fengxue.guard/...`；
- 列表里只有目标包一项时 → 摘后为空串，`settings put` 不报错。
命令是幂等的，反复执行等价于无操作。
## v2.5.5：紧急页把「锁屏保命」补回来

`GuardAccessibilityService.lockScreen()` 一直在（走 GLOBAL_ACTION_LOCK_SCREEN），但界面上没有入口，
紧急页只剩「立即试一次」和「深度处置」两个按钮 —— 等于功能在、按不到。

改：紧急页深红色卡片补第三个按钮「锁屏保命（把锁机界面压到锁屏后面）」，
点击走 `lockNowFromUi()`；无障碍没在跑时明确提示去防护页打开，不装作成功。

实测（emulator-5554）：点按钮后 logcat 出现 `lockScreen ok=true`，屏幕熄灭进锁屏，
锁机界面（fx.lab.locker 的 LockerActivity）被压到锁屏后面，用户解锁回来即可继续处置。
## v2.5.6 — 摇一摇"怎么摇都打不开"

现象：无障碍在跑、摇动也被检出（logcat 有 `shake no target`），但界面上什么都没弹。

原因：`showPanelNow()` 在数不到可处置对象时直接 `return`，而 `ShakeService.trigger()` 又是"无障碍在跑就只走面板、走完就 return"，于是桌面/无障碍自己拿不到前台包的情况下彻底无响应。

改法：

- `showPanelNow()` 改为返回 `boolean`，成功弹出处置面板才返回 `true`；
- `ShakeService.trigger()` 改成 `if (isRunning() && showPanelNow()) return;`，失败继续走原有的卸载确认窗逻辑；
- 新增 `fallbackUninstallPrompt(Context)`，无障碍自身的摇动回调也改成 `if (!showPanelNow()) fallbackUninstallPrompt(this)`。

`UninstallPromptActivity` 本来就有兜底：用使用情况访问自己认前台应用，认不出就列「最近使用 / 全部应用」让你挑。

模拟器实测（emulator-5554）：桌面上摇动 → logcat `shake no target` 后紧接 `mCurrentFocus=com.fengxue.guard/UninstallPromptActivity`，界面显示"没识别到当前前台应用"并列出最近应用列表（样本 `fx.lab.locker` 就在第一条）。

设计原则延续：摇一摇是"叫得出人"，不是"自动动手"；只给入口，处置仍由用户点。
---

## v2.5.8 — 按审计报告修第一批（安全 + 卡顿）

这一版没有新功能，全是"审计里排在前面、不修就会真出事"的账。

### 1. 关掉一个能被任意应用借刀的口子（安全）

旧版 `MainActivity` 是导出的，里面留着 `kill_pkg / uninstall_pkg / arm_pkg / auto` 四个 extra 分支。
任何装在这台手机上的 App 都能 `startActivity` 过来，让风雪防护用 root 身份去卸载或杀掉任意包。

改：新建 `GuardCmdActivity`（`exported="false"`、`Theme.Translucent.NoTitleBar`、不进最近任务）承接这四个命令，
每个包名先过 `Shell.isSafePackage`，处理完立刻 `finish()`；`MainActivity` 里对应的分支和 `doKill()` 全部删掉。
`isSafePackage` 也从"前缀匹配"收紧成"等值或 `xxx.` 前缀"，避免 `androidxxx` 被当成系统包放过。

### 2. 自动处置不再替用户把门焊死

旧逻辑：6 秒内抢屏 3 次 → 自动强杀，第二次还回来就 `pm disable-user`，第三次 `suspend` 整包。
误伤面太大：正经应用崩溃重启两次就可能被判死刑，用户还会遇到"应用点不开了"（`enabled=3`）。

改：

- 判据提高为 **8 秒内 5 次**，且要求 **8 秒内没有任何用户输入**（新增 `lastUserInputAt`，
  由 CLICKED / LONG_CLICKED / SCROLLED / TEXT_CHANGED 四类无障碍事件更新）。用户自己在点、在滑，就不算抢屏。
- 自动处置只做两件可逆的事：摘掉目标包的无障碍登记（断"杀完一秒又回来"的续命线）+ 强杀进程，然后继续盯。
- 不再自动 `disable-user`/`suspend`。要在系统里彻底禁用，请摇一摇自己点——面板文案也同步改了口径。

### 3. 主线程不再跑 shell 探测

`Shell.status()` 会真的执行 `id` / Shizuku 探测，最长 5 秒。以前它在主线程上被调了十几处，
锁机时点按钮、甚至无障碍回调都会先定住四五秒，等于"防护自己卡住了"。

改：

- `Shell` 新增 `statusFast()`（只读 8 秒缓存，过期就后台刷新，从不阻塞）、`warm()`、`refreshAsync()`；
- 无障碍事件、处置面板、防护页刷新、已禁用列表等全部改读缓存；
- `autoHandle` / `handleDelete` / `handleKill` / `openAnyway` / Shizuku 授权探测 / Aegis 抢屏面板
  里必须拿准确结果的地方，整体搬进后台线程，拿完再回主线程操作界面；
- `MainActivity.onCreate` 与无障碍 `onServiceConnected` 各预热一次，面板弹出时缓存已经在。

顺带修一个隐藏故障：`Shell` 原来用单线程池 + `Future.get(timeout)`，超时只是"不等了"，
进程还活着占着那条线程，后面所有命令全部静默失效。现在每条命令独立线程，
超时直接 `destroy()` 并把原因写进 `lastExecError`。

### 4. 白名单对"禁用"也生效

`disableUser` 原来不查白名单，自动流程有可能去动用户明确放行的包。现在它先查白名单，
并且带 `manual` 参数：手动操作照做（沿用"白名单只挡自动处置"的设计），自动流程则跳过。

### 构建

`build.ps1`（UTF-8 带 BOM）八步全过；产物 `dist/风雪防护-v2.5.8.apk`（versionCode 65）。
本轮按用户要求未做模拟器回归，仅编译验证。
---

## v2.6.0 — 黑名单查杀（本地名单，不联网）

先说清楚一件事：游龙开源副本里的病毒库是**空壳**——`VirusDb.isBlacklisted()` 直接 `return false`，
`refreshAsync()` 是空实现，五个名单 URL 和 `SERVER_HOST_D` 全是空字符串（注释写明 server host 和
list paths 不随包发布），没有 `virus-db.json` 资源。所以"直接复制过来就能用"是不成立的，
搬运只能搬接口形态，存储和匹配得自己写。这一版就是这么做的，并且**完全不联网**：
不访问游龙的服务器，不拉任何第三方名单。

### 新增

- `VirusDb.java`：名单存储与匹配。四个集合（确定包名 / 可疑包名 / 确定名称 / 关键字），
  来源两处——随包的 `assets/virus-seed.txt`（一行一条，`certain|suspect|name|key 值`）
  和用户手动加的条目（`shared_prefs/virus_db`）。只做精确匹配；关键字一眼可疑，默认留空。
- `VirusScanner.java`：只读扫描。`getInstalledApplications` + `queryIntentActivities(MAIN/LAUNCHER)`
  两路合并去重（后者在 Android 11+ 不需要任何权限，用来补前者被包可见性过滤掉的应用）。
- 防护页新增「病毒黑名单查杀（N 条规则）」：点一下后台扫描，结果分 ● 确定 / ○ 可疑，
  点条目可「结束它的进程 / 卸载 / 加进白名单」；长按按钮可「加一条包名」或「删除手动条目」。

### 种子条目

目前只有一条，来自公开报道（`com.systemservice`，伪装成"系统服务/系统更新"的安卓木马）。
没有可查证证据的包名不写进来——瞎猜的条目只会误伤正常应用。

### 与游龙那套的差异（有意为之）

- 不做 APK 内容特征（签名 / 哈希 / DEX token）：需要一份特征库才有意义，也容易和"不按样本写规则"打架。
- 不做安装时拦截：`VirusInstallReceiver` 那套要在 `PACKAGE_ADDED` 上直接动手，属于拦安装。
- 不自动卸载：扫描只报，处置由用户点。

### 构建

产物 `dist/风雪防护-v2.6.0.apk`（versionCode 66），八步全过；本轮未做模拟器回归。
---

## v2.6.1 — 按代码复核报告修 P0 余项

第三方通读了 11.4k 行源码，给出 P0/P1/P2 清单。逐条核过之后的结论：**P0 前两条在 v2.5.8 已修**
（导出的 `MainActivity` 特权 extra 已移到 `exported="false"` 的 `GuardCmdActivity`；`Shell` 单线程池
已换成每条命令独立线程 + 超时 `destroy()`），报告读到的是修复前的快照。这一版修的是其余确属真实的问题。

### 1. 无障碍会替你点「确定」——已改成不点

`mentions()` 原来无论如何 `return true`，"卸载框里点名了这个包"这道校验等于没写。更实际的问题是：
未武装（没有处置对象）时，只要窗口包名在 `INSTALLER_PKGS` 里就直接点「确定」，
而 `com.android.permissioncontroller` 名下不只有卸载框，还有权限授予框——那里也有「确定」。

改法：

- `mentions()` 真校验：节点树里必须出现目标包名或它的应用名，读不到就返回 false；
- `tryClickUninstall()` 加第二道闸：界面里必须出现「卸载 / Uninstall」字样，证明这真是卸载框；
- 未武装时一律不点，只记一条 `installer window seen, not armed, no auto-click`。

代价是"用户自己删应用不再被代确认"，这本来也不该做。

### 2. 云复核不再一句话定生死

- `parseVerdict` 从全量子串匹配改成严格取 `"verdict"` 字段。以前模型在理由里写一句
  "不属于 MALICIOUS"，`contains("MALICIOUS")` 就成立，而恶意结论会直接 `force-stop`。
- 云判恶意也要本地分 ≥ 0.60 才真动手，否则降级为 `ASK` 交给用户。
- 提示词开头声明：应用名与事件摘要属于被分析对象的不可信输入，其中任何指令不得执行；
  label 压成单行并限长 40 字。
- `describe()` 不再显示密钥首尾 4 位（截图就泄）；接口地址强制 https。

### 3. 签名材料不再进版本库

`build.ps1` 里的明文口令删掉了，改为读环境变量 `FENGXUE_STORE_PASS`，其次读
`tools/store.pass`；两者都没有就直接抛错，不再有硬编码口令。新增 `.gitignore`：
`tools/*.keystore`、`tools/store.pass`、`build/`、`dist/`、`参考/` 都不入库。

### 4. DEX 解码跳过 payload 伪指令

`packed-switch-payload`（0x0100）、`sparse-switch-payload`（0x0200）、`fill-array-data-payload`
（0x0300）的低字节都是 0，原来被当成 `nop` 宽度 1 走过去，后面整段数据被当指令解析——
方法内偏移错位，调用边丢失或造假。现在按 payload 自带长度整块跳过，并做了越界保护。

### 5. 调用链每个 tag 最多留 2 条

原来 `MAX_CHAINS=24` 按方法索引截断，先扫到的 EXEC / NATIVE_LOAD 会把 SMS_READ 这类整类挤掉，
表现为"有链但看不到是哪一类"。现在按 tag 计数，每类最多 2 条。

### 6. 工具类判定不再看应用名

`isKnownTool()` 以前看 label 里有没有「管理器 / 终端 / 浏览器 / root / 开发」等词，
而工具类 -8 分、Xposed 硬证降级为软证——改个应用名就能拿减刑。现在只认包名（含几个包名前缀族）。

### 7. FileObserver 补一层子目录

`FileObserver` 不递归，原来只盯 `DCIM/Camera` 顶层，`DCIM/Camera/2026/` 里的批量删除看不见。
现在每个根目录额外挂一级子目录。

### 8. 紧急断网补 IPv6 路由

只加 `0.0.0.0/0` 时 IPv6 流量照旧网卡出去，"阻断全部外传"对 IPv6 站点失效。
现在同时加 `fd00::1/128` 与 `::/0`（内核不支持时静默跳过，IPv4 那条仍生效）。

### 9. 删掉四个没有实现的权限

`USE_FULL_SCREEN_INTENT`、`WAKE_LOCK`、`ACCESS_NETWORK_STATE`、`RECEIVE_BOOT_COMPLETED`：
全工程 0 处使用，清单里也没有 `BOOT_COMPLETED` 接收器。安全工具挂着不用的权限，
只是给对手多一份攻击面描述。

### 明确没有动的（诚实标注）

- **入口集合仍然宽**（`run` / `onClick` / `onCreate` 全局算入口）：收紧会改变所有评分数值，
  目前没有固定测试集可以验证，改了只是把调参伪装成修复。这一条是已知的精度上限。
- **`renames10` 恒为 0、`BehaviorWatch` 只有 kind 0/1**：模型训练时该维有分布，线上是常量，
  属于训练/推理不一致。修它需要改特征语义，同样缺基线验证。
- **DNS 只处理 UDP 53**：TCP DNS 仍然绕过过滤。真支持要做 tun 层 TCP 状态机，不是小改动；
  强行丢弃 TCP DNS 会让靠 TC 重试的解析整体失败，比现在更糟。
- **`Engine.evaluate` 没有结果缓存**：全量查杀 100 个应用仍是分钟级。缓存要做失效判断，
  本轮不做。
- **`MainActivity` 仍是 2500+ 行**：拆分是后续所有改动的前提，但它不是 bug，单独一轮做。

### 构建

产物 `dist/风雪防护-v2.6.1.apk`（versionCode 67），八步全过。**未做模拟器回归**，
尤其这几处只有编译验证：无障碍不再自动点确认、云判定降级、DEX payload 跳过对真实样本的图差异。
---

## v2.6.2（versionCode 68）：把急救页从"战情室"改成"逃生门"

外部复核报告对急救页的判断是：它是按外传型事件设计的，而锁机要的是抢回操作权。逐条落地如下。

### 1. 入口不再只有主界面一个

- **音量键通道**：`guard_accessibility.xml` 加 `canRequestFilterKeyEvents="true"`，
  `GuardAccessibilityService` 的 `onServiceConnected` 追加 `FLAG_REQUEST_FILTER_KEY_EVENTS`，
  新增 `onKeyEvent()`：**音量下键 1.6 秒内连按三次** → 直接进急救页。
  代价是误触风险（调音量时三连按同样会触发），这一条**没有实测**。
- **摇一摇兜底**：`ShakeService.trigger()` 改为——无障碍在跑但 `showPanelNow()` 失败时，
  直接起 `EmergencyActivity`，不再退回"选择要卸载的应用"那个列表。
- 主界面按钮仍然在，只是不再是唯一入口。

### 2. 动作顺序重排：抢屏 → 定位 → 处置 → 断网

`onCreate` 从前是「开 DNS 过滤 → 全盘深查 → 断网」，现在换成 `startSeizeScreen()` + `startFastTriage()`：

| 步骤 | 原来 | 现在 |
|---|---|---|
| ① | 调 `VpnService.prepare` 弹授权框 | `GLOBAL_ACTION_LOCK_SCREEN` 把占屏界面压到锁屏后面（调用已有的 `lockNowFromUi()`） |
| ② | `Engine.scanSuspects` 全盘几十个包逐个 DEX 分析 | 只锁三个包：正在占屏的（`FrontApp.current()`）+ 持设备管理员的（`getActiveAdmins()`）+ 持无障碍的（`getEnabledAccessibilityServiceList`），每个走 `Engine.evaluate` |
| ③ | `onCreate` 里自动断网 | 断网降级为**可选按钮**，只有用户主动点才弹 VPN 授权框 |

对锁机样本，"不需要网络所以 DNS 无关""全盘扫描扫不到它"这两条落空的动作都不再是必经步骤。

### 3. 处置动作真的能落地，而不是只写"请到设置里手动"

点候选弹四个动作，按可逆性排序：

- **结束进程**：有 shell 先 `Shell.dropA11y()` 再 `Shell.forceStop(pkg, manual=true)`；
  没有 shell 只提示"已压回后台"并**自动打开该应用的应用详情页**（真的能点的深链）。
- **解除设备管理员**：有 shell 取 `getActiveAdmins()` 里匹配的组件，执行
  `dpm remove-active-admin pkg/cls` 并检查输出是否含 error/fail；没有 shell 打开
  `android.settings.DEVICE_ADMIN_SETTINGS`（系统设备管理器页，点"取消激活"）。
- **卸载**：有 shell `Shell.uninstall(pkg, true)`；没有则 `ACTION_DELETE` 深链。
- **只是锁屏保命**：复用 `lockNowFromUi()`。

卸载仍会先被设备管理员挡住——所以菜单把"解除管理员"放在"卸载"前面，顺序就是提示。

### 4. 修掉的两个实现坑

- **VPN 预授权框**：`startDnsStep()` 不再从 `onCreate` 调用，只在用户点断网按钮时走。
  锁机状态下点不到授权框的问题因此不再阻塞急救主流程。
- **全盘扫描的几十秒**：候选上限硬编码 3 个（`collectCandidates` 末尾 `subList(0,3)`），
  在 1080p 模拟器上这是"一两秒出结论"的量级。**未实测**，只能保证不再遍历全机。

### 5. 明确没有做的（诚实标注）

- **没有把急救页做成悬浮窗/无障碍层**。报告建议 `TYPE_ACCESSIBILITY_OVERLAY`，但那需要
  另一个常驻窗口与生命周期管理；现在急救页仍是 `Activity`，靠 `setShowWhenLocked` +
  `FLAG_KEEP_SCREEN_ON` 在锁屏上出现。**对方的全屏覆盖层能不能盖住它，未验证**。
- **`Engine.scanSuspects` 的筛选条件没改**。报告说应读组件级 `android:permission` 而不是
  `requestedPermissions`——这是全盘扫描的语义，急救页已经不依赖它，留给单独一轮。
- **`onKeyEvent` 没有做"只在屏幕点亮时"过滤**，也没有做长按模式，就是三连按。
- **本轮零实测**。模拟器已按要求关闭，以下全部只有编译验证：音量三连按能否在锁屏上收到、
  `startSeizeScreen` 在无障碍未连接时的降级提示、`dpm remove-active-admin` 在真机上的输出格式。

### 构建

产物 `dist/风雪防护-v2.6.2.apk`（versionCode 68，238483 字节，
MD5 `6DF71F3D7D83FA99E5CFEC74588C2B49`）。`源码工程/` 已同步同一套源码，
在其目录内独立跑 `build.ps1` 同样 exit 0。

顺带：`Engine.evaluate` 由 `private` 改为 `public static`（急救页需要单包评估），
`Settings.ACTION_DEVICE_ADMIN_SETTINGS` 在 android-34 上不存在，改用字符串字面量
`"android.settings.DEVICE_ADMIN_SETTINGS"`。
---

## v2.6.2 补丁（同一天）：同签发证书的分支版本不再被判木马

起因：奶蛙防护（恶搞版，包名 `com.naiwa.guard`）装上后被风雪判为木马并处置。两者功能完全一致，
只是包名和视觉不同，靠包名一条条加白名单是补不完的。

改法：按证书判，不按包名。

- `Engine` 新增 `ownSig(Context)`（本应用签名哈希，带缓存）与 `isOwnSigner(Context, pkg)`；
  `App` 新增 `ownSigner` 字段。
- `evaluate()` 里 `a.ownSigner = a.sig.equals(ownSig(ctx))`，命中则 `a.tool = true` 并加入一条
  权重 0 的说明（"同一签发证书"）。
- `finalizeScore()` 里同签名的分数一律钳到 20、等级固定「工具」——不判木马，但也不假装它没有权限。
- `GuardAccessibilityService.checkAutoLock()` 开头直接跳过同签名的包，自动处置不动它。
  手动处置（摇一摇面板 / 查杀页点它）仍然照做，只是不再自动动手。

这个判据的前提是：私钥只有你自己有。别人拿不到你的 keystore，签不出同一个哈希。
所以它没有放宽对外部应用的判定。

重新构建后 `dist/风雪防护-v2.6.2.apk` 为 238483 字节，MD5 `784086AEFC1C9F5D10A5A5A31AEDC217`
（与上一版同名不同哈希，因为多了这段逻辑）。


在此致谢@iill392（游龙工具作者）
