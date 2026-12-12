# LinuxBox

面向 **arm64(aarch64) Android** 手机/平板的本地 Linux 兼容容器 APK。**仅用于学习与合法用途**，不内置、不协助任何游戏外挂、内存修改或反作弊绕过。

## 阶段划分

| 阶段 | 内容 | 状态 |
| --- | --- | --- |
| 阶段一 | 终端式外壳：目录布局、就绪检测、子进程会话、命令收发 UI | 已完成 |
| 阶段二 | 首次运行从外部公开直连源拉取 arm64 `proot` 与 Alpine aarch64 rootfs，解压进私有目录，进入容器 shell | 代码已完成；组件运行时下载 |
| 阶段三（预留） | 容器内叠 Box64（x86 用户态转译）+ Wine（Win32 接口转译），仅运行少量合法轻量 Win32 程序 | 仅接入点与安装脚本，未集成二进制 |

## 当前能力（阶段二）

- Kotlin 编写，终端式界面：环境状态、安装组件 / 启动 / 停止、命令输入。
- `ComponentDownloader`：后台下载 proot 与 rootfs，做魔数校验，落地后 `chmod`、用 toybox `tar` 解压；已就位的组件自动跳过。
- 组件未安装时，点启动退回本机 shell 演示界面与命令通道。
- 编译配置：`compileSdk/targetSdk = 36`、`minSdk = 24`、仅 `arm64-v8a`、JVM 17，兼容最新 Android SDK。

## 目录约定（应用私有目录，无需存储权限）

| 路径 | 内容 |
| --- | --- |
| `filesDir/rootfs` | Linux 根文件系统（Alpine aarch64 解压到此，含 `/bin/sh`） |
| `filesDir/bin` | arm64 预编译组件：`proot`；阶段三 Box64 / Wine 放置点 |
| `filesDir/scripts` | 启动脚本，首次运行由 APK assets 拷贝 |
| `filesDir/wineprefix` | Wine 前缀目录（阶段三接入点，默认不创建） |

## 组件来源（外部直连，不入库）

组件**不打进 APK、不放进仓库**。首次点「下载并安装组件」从下列公开源直连下载；来源、版本、大小、SHA-256 快照见 `components/MANIFEST.md`：

- **proot**：github.com/selkies-project/proot-next，Release 资产 `proot-aarch64`（静态链接 ELF）。
- **rootfs**：dl-cdn.alpinelinux.org，Alpine aarch64 minirootfs 3.25.0。
- 下载时分别校验 ELF 魔数 `7f 45 4c 46` 与 gzip 魔数 `1f 8b`。
- 仅适配 aarch64；x86_64 模拟器或其它 ABI 不可用，arm64 真机兼容性需实机验证。

## 阶段三接入点（Box64 + Wine）

- 接入脚本：`app/src/main/assets/scripts/install-box64-wine.sh`（在容器内运行的占位安装步骤）。
- 进入容器后，由容器内脚本调用 Box64 转译 x86 指令，再交给 Wine 加载 Win32 程序；前缀目录用 `filesDir/wineprefix`。
- Box64 / Wine 二进制**不在本 APK 内**，需在容器内自行获取或编译；这条路只可能跑少量老的 2D / DX9 轻量程序，性能与兼容性都有限。

## 明确做不到

- **本地跑完整 Windows**：ARM64 手机上没有可用的 Windows 内核/驱动/镜像，也没有可用的 KVM 虚拟机，本工程不承诺、不提供。
- 跑不动 UE5 / DX12 近三四年大作、开放世界大作，以及任何带内核反作弊的联机游戏。
- 远程连自己的 Windows 电脑属于另一条独立的客户端路线，不在本容器工程内。

## 构建

- JDK 17、Gradle 8.9、Android SDK platform 36、build-tools 36.0.0。
- `local.properties` 中 `sdk.dir` 指向本机 SDK 目录（不入库）。
- Debug 包：`gradle assembleDebug`，产物在 `app/build/outputs/apk/debug/`。

## 合规边界

- 本工程只提供通用 Linux 兼容容器与转译接入框架。
- 不提供、不移植、不运行任何作弊器、外挂、内存修改器或反作弊绕过手段。
- 使用 Wine 运行的程序须为你拥有合法授权的软件。
