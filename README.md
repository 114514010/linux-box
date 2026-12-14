# LinuxBox

**在 arm64 安卓手机/平板上跑一个本地 Linux 容器，装完 APK 点两下就能进 shell。**

不用 root、不用刷机、不用电脑。组件随包内置，首次点「初始化环境」解压即可，全程离线。

![platform](https://img.shields.io/badge/platform-arm64%20Android-brightgreen) ![sdk](https://img.shields.io/badge/compileSdk-36-blue) ![min](https://img.shields.io/badge/minSdk-24-lightgrey) ![use](https://img.shields.io/badge/use-legal%20only-orange)

## 三十秒看懂

| 问题 | 答案 |
| --- | --- |
| 这是啥 | 一个安卓上的 Linux 容器壳，终端界面 + 命令通道 |
| 能跑什么 | Alpine 里的常规命令行工具：`apk`、`sh`、`vim`、`python3`、`git`…… |
| 跑不了什么 | 完整 Windows、DX12/UE5 大作、带内核反作弊的联机游戏 |
| 需要 root 吗 | 不需要，proot 走用户态 |
| 需要联网吗 | **不需要**，proot 与 rootfs 已随 APK 内置 |
| 装多大 | APK 约 15 MB（内置 rootfs 与 proot），解压后额外占约 9 MB |

## 界面

```text
rootfs: 已就绪 | proot: 已内置 | 容器: 可启动
[ 初始化环境（离线） ]   [ 启动容器 ]   [ 停止容器 ]

—— 初始化环境 ——
proot 已内置，跳过
从内置资源解压 rootfs…
环境就绪，可启动容器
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
2. 打开，点 **初始化环境（离线）**，等状态变成“已就绪 / 已内置 / 可启动”。
3. 点 **启动容器**，输入命令回车。

环境没初始化时点启动会退回本机 shell——可以先验证界面与命令通道。

## 核心设计

**组件怎么进来的**

| 组件 | 打进包内的位置 | 运行时落点 |
| --- | --- | --- |
| proot（aarch64 静态 ELF） | `lib/arm64-v8a/libproot.so` | 直接执行 `nativeLibraryDir/libproot.so`，不释放 |
| Alpine rootfs（gzip 约 4 MB） | `assets/bundled/rootfs.pkg` | 首次运行解压到 `filesDir/rootfs` |

**为什么 proot 要放进 jniLibs**
Android 10+ 对应用私有目录有 W^X 限制，`filesDir` 里的文件不能执行；而 `nativeLibraryDir` 是系统挂载的可执行目录。所以 proot 以 `libproot.so` 的形式随包进入该目录，既不用释放也能执行。

**为什么 rootfs 改名 `.pkg`**
aapt 打包时会自动把 `.gz`/`.tgz` 资源 gunzip 并改名，导致包内归档和预期不一致。改成 `.pkg` 后保持 gzip 原样，4 MB 而非 9 MB。

## 两种构建

| 构建 | 组件来源 | 联网 | 产物大小 |
| --- | --- | --- | --- |
| **内置离线版**（默认） | `jniLibs/libproot.so` + `assets/bundled/rootfs.pkg` | 不需要 | 约 15 MB |
| 精简版（仓库源码默认可编） | 运行时从外部直连下载 | 首次需要 | 约 3.2 MB |

仓库为纯文本，**不托管二进制**，所以 clone 下来直接编得到的是精简版；要内置离线版，把两个文件放回下列位置再编译：

```bash
cp proot-aarch64        app/src/main/jniLibs/arm64-v8a/libproot.so
cp rootfs.tar.gz        app/src/main/assets/bundled/rootfs.pkg
```

组件来源、版本、大小、SHA-256 快照见 [`components/MANIFEST.md`](components/MANIFEST.md)。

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

## 路线图

| 阶段 | 内容 | 状态 |
| --- | --- | --- |
| 一 | 终端外壳：目录布局、就绪检测、子进程会话、命令 UI | 完成 |
| 二 | 组件安装（内置离线 / 外部下载双路）、魔数校验、解压、进 shell | 完成 |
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

**为什么有的按钮点了没反应 / 报 permission denied？**
targetSdk 36 下 Android 对应用私有目录的执行限制很严（W^X）。proot 本身放在 `nativeLibraryDir` 不受影响，但 guest 里的 `/bin/sh` 位于 `filesDir/rootfs`，部分 ROM 会拒绝执行。若遇到，请把完整报错发到 Issues。

**真机没跑起来怎么办？**
proot 是社区静态构建，不同 ROM 的内核限制（`noexec`、seccomp、W^X）会影响运行。带上机型、系统版本、终端报错开 Issue。

## 合规边界

- 只提供通用 Linux 兼容容器与转译接入框架。
- 不提供、不移植、不运行任何作弊器、外挂、内存修改器或反作弊绕过手段。
- 使用 Wine 运行的程序须为你拥有合法授权的软件。

## 许可

仅供学习与个人合法使用。第三方组件遵循各自许可：proot 为 GPL-2.0，Alpine 及其收录包各按自身许可。
