# LinuxBox

**在 arm64 安卓手机/平板上跑一个本地 Linux 容器，装完 APK 点两下就能进 shell。**

不用 root、不用刷机、不用电脑。APK 首次运行自动下载 `proot` 和 Alpine rootfs，解压到应用私有目录，点一下就进容器。

![platform](https://img.shields.io/badge/platform-arm64%20Android-brightgreen) ![sdk](https://img.shields.io/badge/compileSdk-36-blue) ![min](https://img.shields.io/badge/minSdk-24-lightgrey) ![use](https://img.shields.io/badge/use-legal%20only-orange)

## 三十秒看懂

| 问题 | 答案 |
| --- | --- |
| 这是啥 | 一个安卓上的 Linux 容器壳，终端界面 + 命令通道 |
| 能跑什么 | Alpine 里的常规命令行工具：`apk`、`sh`、`vim`、`python3`、`git`…… |
| 跑不了什么 | 完整 Windows、DX12/UE5 大作、带内核反作弊的联机游戏 |
| 需要 root 吗 | 不需要，proot 走用户态 |
| 需要联网吗 | 首次要（下组件约 11 MB），之后离线可用 |
| 装多大 | APK 约 3.2 MB；组件另算，rootfs 解压后约 9 MB |

## 界面

```text
rootfs: 已就绪 | proot: 已就位 | 容器: 可启动
[ 下载并安装组件 ]   [ 启动容器 ]   [ 停止容器 ]

—— 开始安装组件 ——
下载 proot (arm64)…
proot 就位
下载 Alpine rootfs (aarch64)…
校验 rootfs 格式…
解压 rootfs…
组件就绪，可启动容器
—— 启动容器 ——
/ # uname -m
aarch64
/ # cat /etc/alpine-release
3.25.0
/ # apk add --no-cache bash
OK: 9 MiB in 19 packages
/ #
```

## 三步上手

1. 装 APK（debug 签名，允许侧载）。
2. 打开，点 **下载并安装组件**，等状态行两条都变成“就位 / 就绪”。
3. 点 **启动容器**，输入命令回车。

组件没装好时点启动，会退回本机 shell——可以先验证界面和命令通道通不通。

## 能力边界

**能做到**

- 本地起一个 Alpine Linux 环境：装包、跑脚本、改文件、写代码。
- 终端里收发命令，输出实时滚动。
- 数据放应用私有目录，不申请存储权限。

**做不到**

- **本地跑完整 Windows**：ARM64 上没有可用的 Windows 内核/驱动/镜像，也没有 KVM；不承诺、不提供。
- 跑 UE5 / DX12 近三四年大作、开放世界大作。
- 跑任何带内核反作弊的联机游戏。
- 桌面级体验：这是手机上一个用户态容器，别按台式机预期。

## 组件来源（外部直连，不进仓库）

组件不打进 APK、不放仓库，运行时下载。来源、版本、大小、SHA-256 快照见 [`components/MANIFEST.md`](components/MANIFEST.md)。

| 组件 | 来源 | 大小 |
| --- | --- | --- |
| proot | github.com/selkies-project/proot-next，`proot-aarch64`（静态 ELF） | 7.55 MB |
| rootfs | dl-cdn.alpinelinux.org，Alpine 3.25.0 aarch64 minirootfs | 4.04 MB |

下载时分别校验 ELF 魔数 `7f 45 4c 46` 与 gzip 魔数 `1f 8b`，防止拿到错误页面。

## 目录约定

| 路径 | 内容 |
| --- | --- |
| `filesDir/rootfs` | Alpine 根文件系统（含 `/bin/sh`） |
| `filesDir/bin` | `proot`；阶段三 Box64 / Wine 放置点 |
| `filesDir/scripts` | 启动脚本，首次运行从 assets 拷贝 |
| `filesDir/wineprefix` | Wine 前缀目录（阶段三接入点，默认不创建） |

## 路线图

| 阶段 | 内容 | 状态 |
| --- | --- | --- |
| 一 | 终端外壳：目录布局、就绪检测、子进程会话、命令 UI | 完成 |
| 二 | 外部直连下载 proot + rootfs，魔数校验、解压、进 shell | 完成 |
| 三 | 容器内叠 Box64（x86 转译）+ Wine（Win32 转译） | 仅接入点与占位脚本，二进制未集成 |

阶段三接入脚本：`app/src/main/assets/scripts/install-box64-wine.sh`。Box64 / Wine 二进制不在本 APK 内，需在容器内自行获取或编译；这条路只可能跑少量老的 2D / DX9 轻量程序。

## 构建

```bash
# 需要 JDK 17、Gradle 8.9、Android SDK platform 36 + build-tools 36.0.0
echo "sdk.dir=/path/to/android-sdk" > local.properties
gradle assembleDebug   # 产物在 app/build/outputs/apk/debug/
```

技术栈：Kotlin 1.9.25、AGP 8.7.3、compileSdk/targetSdk 36、minSdk 24、仅 `arm64-v8a`、JVM 17。

## 常见问题

**为什么只支持 arm64？**
proot 和 rootfs 都是 aarch64 构建。x86_64 模拟器、armeabi-v7a 老设备都跑不了。

**为什么组件要单独下载？**
rootfs 解压后近 9 MB、proot 7.5 MB，打进 APK 会让包体翻几倍，而且组件一更新就得重发 APK。

**真机没跑起来怎么办？**
proot 是社区静态构建，不同 ROM 的内核限制（`noexec`、seccomp 等）会影响运行。把终端报错发到 Issues，能改的改，改不了的会说明原因。

## 合规边界

- 只提供通用 Linux 兼容容器与转译接入框架。
- 不提供、不移植、不运行任何作弊器、外挂、内存修改器或反作弊绕过手段。
- 使用 Wine 运行的程序须为你拥有合法授权的软件。

## 许可

仅供学习与个人合法使用。第三方组件遵循各自许可：proot 为 GPL-2.0，Alpine 及其收录包各按自身许可。
