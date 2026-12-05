# kwifi

极简轻量的跨平台热点控制台（**v1.1.0**），同时提供 **Windows 10/11 原生单文件版本**与 **Android 超低内存原生 APK**，采用统一的**现代极简工具风**界面（高对比净面卡片、等宽实时速率、浅色 / OLED 深色双主题），并支持**未联网也能开启本地热点**。

> 完整版本变更请查看 [CHANGELOG.md](CHANGELOG.md)。

## 下载与快速开始

前往 [GitHub Releases](https://github.com/halfkite/kwifi/releases) 下载对应平台的正式版安装包：

- **Windows 10 / 11**：下载 `kwifi-1.1.0.exe`（单个可执行文件，无需 Node.js、.NET 或其他运行时，放到任意目录双击运行）。
- **Android 8.0+**：下载 `kwifi-1.1.0.apk` 安装使用（极简原生打包，体积约 67 KB）。

## 核心特性

### 1. Windows 端（现代极简控制台 & 托盘超低内存）
- **开 / 关 / 重启热点**：联网时优先使用 WinRT `NetworkOperatorTetheringManager`，自动配置名称、密码与频段（自动 / 2.4 GHz / 5 GHz）。
- **未联网也能开启热点（默认开启）**：检测到无外网连接时，自动通过 WinRT `WiFiDirectAdvertisementPublisher` Legacy SoftAP 创建标准 WPA2 本地热点（不可用时回落承载网络），满足局域网传输与离线联机需求。
- **实时设备与智能识别**：基于 ARP + `hosts.ics` + 反向 DNS + NetBIOS 与 OUI 品牌规则识别手机/平板/电脑/主机名称与型号，支持随机 MAC 合并、别名与备注持久化。
- **单设备限速与优先级 P1–P5**：内嵌 WinDivert 数据面（`ttlfix`）实时执行各设备下载/上传 Mbps 限速与 5 档优先级调度（含本机优先级）。
- **封禁 / 黑名单与隐身模式**：按 MAC + IPv4/IPv6 双向丢包封禁；隐身模式支持屏蔽热点网卡 IPv6、阻断 mDNS/LLMNR/NetBIOS 组播探测、将出站包 TTL 统一改写为 128。
- **关闭界面退回托盘释放内存**：关闭窗口退回托盘时自动释放 WebView2 控制器与渲染进程并修剪工作集，再次打开按需重建。
- **免确认开机自启**：基于 Windows 计划任务 `\KwifiAutoStart`（`HighestAvailable`）实现首次授权后开机静默驻留托盘（0 次 UAC 弹窗），并支持开机自动开热点与一键平滑接管旧版进程。

### 2. Android 端（超低内存原生架构）
- **极致轻量化**：纯 Java 17 + Android Framework 原生视图 + R8 Full Mode 深度压缩，**零 Compose / Flutter / WebView / AppCompat / Material 重库 / 位图资源**，自定义零分配 `SparklineView` 实时曲线图；无后台守护时切后台自动停止轮询，并在设置页实时展示当前进程 PSS 内存占用。
- **未联网也能开启热点（默认开启）**：未检测到外网上行接口时优先调用 `cmd wifi start-softap` 开启本地热点，总览页明确提示离线运行状态。
- **三层权限自适配**：

| 权限模式 | 热点开关 / 重启 | 设备 / ARP 发现 | MAC + IP 双向封禁 | 单设备限速 & P1–P5 优先级 | 隐身模式（IPv6 / 组播 / TTL 64·128） |
|---|---|---|---|---|---|
| **Root** | 支持 | 完整（`ip neigh` + DHCP 租约） | 支持（`iptables` + `ip6tables`） | 支持（`tc HTB` / `iptables hashlimit`） | 支持 |
| **Shizuku** | 支持 | 完整（`ip neigh` + DHCP 租约） | 需 Root（可保存配置） | 需 Root（可保存配置） | 需 Root（可保存配置） |
| **只读降级** | 引导系统热点设置 | 已保存历史与基础 ARP | 需 Root | 需 Root | 需 Root |

- **三页精简界面**：总览（Hero 开关 + 一键复制/显隐凭证 + 实时速率曲线 + 总带宽/本机优先级）、设备（已连接/黑名单分段切换 + 限速/备注编辑弹窗）、隐身与设置（IPv6/组播/TTL `64`·`128` 切换 + 能力矩阵 + 可选低功耗前台守护 + 环境诊断）。

## Windows 命令行参数

```text
kwifi.exe --tray               静默启动到系统托盘（计划任务默认参数）
kwifi.exe --autostart on       开启免确认开机自启（并清理旧版残留）
kwifi.exe --autostart off      关闭开机自启（并清理所有自启项）
kwifi.exe --autostart status   检查当前自启状态与路径匹配情况
kwifi.exe --selftest           运行环境自检并输出诊断报告
```

## 从源码构建

### Windows 端（需 Windows 与 `zig 0.16.0`）

```powershell
powershell -ExecutionPolicy Bypass -File native\build.ps1
```

产物为仓库根目录下的单文件 `kwifi.exe`（内嵌 Web UI、`ps\net.ps1`、`ttlfix.exe`、`WinDivert` 驱动与 `WebView2Loader.dll`），并归档到 `builds\`。

### Android 端（需 JDK 17 与 Android SDK）

```powershell
powershell -ExecutionPolicy Bypass -File android\build.ps1
```

或在 Linux / macOS：

```bash
cd android
./gradlew testReleaseUnitTest assembleRelease
```

产物位于 `android/kwifi-1.1.0.apk`（及 `android/app/build/outputs/apk/release/app-release.apk`）并自动归档到 `builds\`。

## 数据位置与隐私声明

- **Windows**：配置与日志保存在本地 `%LOCALAPPDATA%\Kwifi\data\`（`config.json`、`devices.json`、`server.log`、`kwifi.log`）。
- **Android**：配置与设备规则保存在应用私有 `SharedPreferences`，不申请存储/通讯录等无关权限。
- **隐私与溯源**：本程序不会向任何外部服务器上传任何网络配置或设备信息；所有发布二进制均由 `.github/workflows/release.yml` 与 `.github/workflows/build.yml` 从仓库源码构建。

## 已知限制

- 控制热点、限速、封禁与隐身改写需要系统高权限（Windows 管理员 / Android Root 或 Shizuku）。
- 隐身模式仅处理常见特征（TTL、组播探测、IPv6），不能保证绕过所有网络共享检测机制。
- 请仅在自己拥有或获授权的网络环境中使用本工具（[MIT License](LICENSE)）。
