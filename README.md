# kwifi

Windows 10/11 上的热点工具：一键开热点、按设备限速、优先级分档、隐身连接模式。

## 下载

到 [Releases](https://github.com/halfkite/kwifi/releases) 下载 `kwifi-N.N.N.exe`
（N.N.N 是版本号），放到任意文件夹双击运行。

控制热点需要管理员权限，第一次运行会弹 UAC，点「是」即可。

## 功能

| 功能 | 说明 |
|---|---|
| 开/关/重启热点 | WinRT `NetworkOperatorTetheringManager`，失败回落承载网络 + ICS |
| 设备列表 | ARP + 反向 DNS + NetBIOS，在线/历史设备都能看到 |
| 改名 / 备注 | 按 MAC 保存，离线也保留 |
| 单设备限速 | 每个方向一个开关 + Mbps 输入，数据面令牌桶执行 |
| 优先级 P1–P5 | 数字越小越优先，总带宽吃满时只放行高优先级 |
| 本机优先级 | 单独一档，与客户端同场比较 |
| 封禁 / 黑名单 | 数据面双向丢弃，封禁设备常驻黑名单卡片 |
| 隐身模式 | 屏蔽 IPv6、组播探测、TTL 归一 |
| 开机自启（免确认） | 注册 Windows 计划任务 `\KwifiAutoStart`（最高权限登录触发），开机 0 次 UAC 弹窗直接驻留托盘 |
| 开机自启热点 | 登录后自动开启热点，配合「开机自启」实现开机全自动开热点 |
| 主题 | 默认浅色，右上角可切深色 |

### 开机自启（一次授权，之后 0 次确认）

程序使用单一的 Windows 计划任务（`\KwifiAutoStart`，`InteractiveToken` + `HighestAvailable`）实现开机静默提权启动：

- 在「程序设置」打开 **开机自启（免确认）**：仅首次需要点一次「是」（如当前已是管理员则直接生效）
- 启用时会自动清理旧版注册表 `Run`、`Startup` 快捷方式、旧计划任务及旧服务残留，避免重复启动或多次弹窗
- 此后每次开机登录后，程序直接以管理员权限静默驻留托盘，**不再弹出任何 UAC 确认框**
- 若同时打开 **开机自启热点**，会在系统网络就绪后自动开启热点

命令行控制（需管理员权限或将自动提权一次）：

```
kwifi.exe --autostart on       开启免确认开机自启（并清理旧版自启项）
kwifi.exe --autostart off      关闭开机自启（并清理所有自启项）
kwifi.exe --autostart status   检查当前自启状态
```

## 代码签名

免费代码签名由 [SignPath.io](https://about.signpath.io) 提供，证书由
[SignPath Foundation](https://signpath.org) 签出 —— 申请中，尚未生效，当前版本未签名。

- Approvers：仓库所有者（每次签名请求需人工批准）
- 隐私：本程序不会向你未指定的联网系统传输任何信息。热点名、密码、设备名、限速都只
  保存在本地 `%LOCALAPPDATA%\Kwifi\data`，从不上传
- 所有二进制均由 `.github/workflows/build.yml` 从本仓库源码构建，没有仓库外产出的文件
## 数据位置

```
%LOCALAPPDATA%\Kwifi\data\
```

`config.json`（热点名、密码、带宽策略、自启开关）、`devices.json`（设备名、备注、
限速、黑名单）、`server.log`、`kwifi.log`。卸载程序直接关闭自启后删除 exe 与该目录即可。

## 已知限制

- 控制热点必须管理员权限；若手动普通权限启动且未点击「授予管理员权限」，程序仍驻留托盘但无法开关热点
- 隐身只处理 TTL / 组播 / IPv6 这类常见特征，不保证绕过所有检测手段
- 仅对自己拥有或被授权的网络使用