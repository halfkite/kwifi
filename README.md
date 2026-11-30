# kwifi

Windows 10 / 11 轻量热点控制台：单个约 1.2 MB 的原生可执行文件，无需 Node.js、.NET 或其他运行时，开箱即用。支持一键开关热点、实时设备列表与速率监控、单设备限速、五档优先级调度、MAC+IP 封禁、隐身模式，以及**一次授权后 0 次确认的开机自启**。

![kwifi 主界面](docs/window-shot.png)

## 快速开始

1. 前往 [Releases](https://github.com/halfkite/kwifi/releases) 下载最新 `kwifi-1.0.0.exe`，放到任意目录双击运行。
2. 界面默认以普通权限打开，可查看状态、设备与配置；控制热点、限速或封禁时点击顶部「授予管理员权限」并在 UAC 弹窗点「是」即可。
3. 如需开机静默启动并自动开热点，在右侧「程序设置」开启 **开机自启（免确认）** 与 **开机自启热点**（仅首次授权一次，此后每次开机 0 次弹窗）。

> **从旧版本（0.6.x / 0.7.0）升级**：关闭旧版托盘后直接替换 `kwifi.exe` 并启动；若之前开启过旧版注册表 `Run` / 启动文件夹 / 后台服务自启，界面会自动提示「升级为免确认自启」，点击一次即可自动迁移并清理全部旧版残留。

## 核心功能

| 功能 | 说明 |
|---|---|
| 开 / 关 / 重启热点 | 优先使用 WinRT `NetworkOperatorTetheringManager`，不可用时自动回落承载网络 + ICS |
| 实时设备与速率 | 通过 ARP + 反向 DNS + NetBIOS 识别设备，实时统计上行/下行速率，支持离线历史与随机 MAC 合并 |
| 改名 / 备注 | 按 MAC 持久化保存设备名称与备注，离线后依然保留 |
| 单设备限速 | 下载 / 上传独立开关与 Mbps 上限，由内嵌 WinDivert 数据面（`ttlfix`）令牌桶实时限速 |
| 优先级调度 P1–P5 | P1 最高、P5 最低，并支持设置本机优先级；总带宽打满时优先保障高优先级流量 |
| 封禁 / 黑名单 | 按 IP + MAC 双向丢弃数据包（覆盖 IPv4 与 IPv6），封禁设备常驻黑名单并支持随时解封 |
| 隐身模式 | 屏蔽热点网卡 IPv6、阻断 mDNS/LLMNR/NetBIOS 组播探测、将出站包 TTL 统一改写为 128 |
| 开机自启（免确认） | 注册 Windows 计划任务 `\KwifiAutoStart`（`HighestAvailable`），开机以管理员静默驻留托盘，**0 次 UAC 确认** |
| 开机自启热点 | 程序启动后等待网络栈就绪自动开启热点，配合「开机自启」实现开机全自动开热点 |
| 托盘与双主题 | 关闭窗口自动最小化到右下角托盘；支持浅色 / 深色主题切换 |

## 免确认开机自启与命令行

程序采用单一的 Windows 计划任务（`\KwifiAutoStart`，`InteractiveToken` + `HighestAvailable`，允许在电池供电下运行且无运行时间限制）实现开机静默提权启动：

- **一次授权，此后 0 次确认**：在界面打开「开机自启（免确认）」时最多触发一次 UAC（若当前已是管理员则直接生效）；之后每次开机登录直接以管理员权限静默驻留托盘，不再弹出任何确认框。
- **自动清理冲突项**：开启或关闭自启时，自动清理旧版 `HKCU`/`HKU` 注册表 `Run`、`StartupApproved`、启动文件夹 `kwifi.lnk`、旧计划任务 `\Kwifi\KwifiElevated` 与旧版服务 `kwifi`。

支持的命令行参数：

```text
kwifi.exe --tray               静默启动到系统托盘（计划任务默认参数）
kwifi.exe --autostart on       开启免确认开机自启（并清理旧版残留）
kwifi.exe --autostart off      关闭开机自启（并清理所有自启项）
kwifi.exe --autostart status   检查当前自启状态与路径匹配情况
kwifi.exe --selftest           运行环境自检并输出诊断报告
```

## 从源码构建

需要 Windows 环境与 `zig 0.16.0`（已在 PATH 中）：

```powershell
powershell -ExecutionPolicy Bypass -File native\build.ps1
```

产物为仓库根目录下的单文件 `kwifi.exe`（内嵌 Web UI、`ps\net.ps1`、`ttlfix.exe`、`WinDivert` 驱动与 `WebView2Loader.dll`）。

## 数据目录与卸载

```text
%LOCALAPPDATA%\Kwifi\data\
```

包含 `config.json`（热点名称、密码、频段、带宽策略与自启开关）、`devices.json`（设备别名、备注、限速与黑名单）、`server.log` 与 `kwifi.log`。

卸载时只需在界面关闭「开机自启」（或执行 `kwifi.exe --autostart off`）、退出托盘后删除 `kwifi.exe` 与上述数据目录即可，无任何注册表或系统服务残留。

## 代码签名与隐私声明

免费代码签名由 [SignPath.io](https://about.signpath.io) 提供，证书由 [SignPath Foundation](https://signpath.org) 签出 —— 申请中，尚未生效，当前版本未签名。

- **Approvers**：仓库所有者（每次签名请求需人工批准）
- **隐私**：本程序不会向任何外部服务器传输数据；热点名、密码、设备列表、限速与封禁规则均仅保存在本地 `%LOCALAPPDATA%\Kwifi\data`，从不上传
- **构建溯源**：所有发布二进制均由 `.github/workflows/release.yml` 与 `.github/workflows/build.yml` 从本仓库源码自动构建

## 已知限制

- 控制热点、限速与封禁需要管理员权限；若手动以普通权限运行且未授予管理员权限，仅可查看状态与修改配置，无法开启热点
- 隐身模式仅处理 TTL、组播探测与 IPv6 等常见特征，不能保证绕过所有网络共享检测机制
- 请仅在自己拥有或获得授权的网络环境中使用本工具（MIT License）
