# LinuxBox

**在 arm64 安卓手机/平板上跑一个真 Linux 内核。**

不用 root、不用刷机、不用电脑。QEMU 全系统模拟 + 完整内核 + 内置 rootfs，均随 APK 打包，首次点一下解压，全程离线。

![platform](https://img.shields.io/badge/platform-arm64%20Android-brightgreen) ![sdk](https://img.shields.io/badge/compileSdk-36-blue) ![min](https://img.shields.io/badge/minSdk-26-lightgrey) ![use](https://img.shields.io/badge/use-legal%20only-orange)

## 三十秒看懂

| 问题 | 答案 |
| --- | --- |
| 这是啥 | 安卓上的 Linux **虚拟机**：QEMU 全系统模拟，guest 里跑的是真实内核 |
| 跟普通容器差在哪 | proot 共用宿主内核；这里模拟完整 CPU 与内核，不依赖宿主 syscall 白名单 |
| 需要 root 吗 | 不需要，QEMU 跑在应用沙箱内 |
| 需要联网吗 | **不需要**，QEMU、内核、initramfs、rootfs 已随包内置 |
| 装多大 | APK 约 41 MB；首次初始化额外占约 71 MB |
| 能跑什么 | Alpine 里的常规命令行工具：`apk`、`sh`、`python3`、`git`…… |
| 跑不了什么 | 完整 Windows、DX12/UE5 大作、带内核反作弊的联机游戏 |

## 为什么是模拟而不是容器

早先版本走 proot 共用宿主内核。Android 的 seccomp 只放行一部分系统调用，一碰上被禁的就直接 `KILL_PROCESS`，终端里表现为一句 `Bad system call`（退出码 159 = 128 + 31 = SIGSYS）。

换成 QEMU 全系统模拟后，guest 内核自己处理自己的系统调用，发到宿主一侧的只剩 QEMU 自身需要的那一小段——可控、可补丁。代价是慢（双层模拟），换来的是“真内核”。

## 内置了什么

`app/src/main/assets/vm/`（约 71 MB，未压缩）：

| 文件 | 大小 | 作用 |
| --- | --- | --- |
| `bin/qemu-system-aarch64` | 30.3 MB | QEMU 9.1.2 静态 aarch64 构建 |
| `lib/`（52 个 .so） | 28.4 MB | musl loader + 依赖，含打过补丁的 `liburing.so.2` |
| `kernel/Image` | 9.7 MB | Linux 6.12.115-0-virt |
| `kernel/initramfs` | 4.2 MB | 引导用 initramfs |

启动时以 `-M virt -cpu cortex-a72 -accel tcg -display none -serial stdio -nic none` 跑，串口输出直连终端。

## 已经趟平的四个坑

1. **`code=159` / SIGSYS**：`-strace` 定位到 `io_uring_setup`（syscall 425）——Android 对它是 `KILL_PROCESS`，进程在 QEMU 打印版本号前就被杀。修法是把 `liburing.so.2` 里 qemu 实际引用的 5 个入口各写成 `mov w0,#-38; ret`（返回 `-ENOSYS`），补丁版 md5 `0d521d421985e5b96dbe9234fc2c5db3`，文件大小不变。
2. **`exit 1` 无输出**：不传 `-nic none` 时 QEMU 会去找 `efi-virtio.rom` 固件，包里没有就直接退。
3. **`error=13`**：musl loader 必须可执行，`nativeLibraryDir` 不受 W^X 限制，但仍需显式补执行位。
4. **补丁不生效**：素材按 `VmManager.version` 标记是否已解压，改了素材却没抬版本号，真机会一直跑旧的。当前版本 `vm-2`。

## 日志

终端收到的每一行都会写入公共目录，可直接在文件管理器打开：

```text
/storage/emulated/0/Download/LinuxBox/logs/
```

「提交日志」一条按钮三通道并行：GitHub Issue（填一次 token 后免跳转）、匿名粘贴板短链、系统分享。Issue 通道失败会自降级到粘贴板，不阻断导出。

## 构建

```bash
# 需要 JDK 17、Gradle 8.9、Android SDK platform 36 + build-tools 36.0.0
echo "sdk.dir=/path/to/android-sdk" > local.properties
gradle assembleDebug   # 产物在 app/build/outputs/apk/debug/
```

**仓库不托管二进制。** `assets/vm/` 与 `assets/bundled/` 下的素材被 `.gitignore` 排除，clone 后直接编出来的是一个没有虚拟机素材的壳。要得到可用 APK，需自行准备：

```text
app/src/main/assets/vm/bin/qemu-system-aarch64
app/src/main/assets/vm/lib/                    # musl aarch64 依赖 + 补丁 liburing
app/src/main/assets/vm/kernel/Image
app/src/main/assets/vm/kernel/initramfs
app/src/main/assets/bundled/rootfs.zip         # Alpine aarch64 rootfs
```

已发布的 APK 见 Releases（全部为 draft，真机验证后才转正）。

**本仓库不含任何 CI / 自动发布流程**：没有 workflow、没有机器人替你建 release。发版是手工动作——传 APK、建 draft、挂资产都由人来做。`tools/publish_releases.py` 只作为需要批量同步时的手动工具保留，不随 push 自动运行。

技术栈：Kotlin 1.9.25、AGP 8.7.3、compileSdk 36、targetSdk 28、minSdk 26、仅 `arm64-v8a`。

## 安全与审计修复

外部审计两轮（C-1~C-12、L-1~L-18 与 LW-2~LW-5）指出的仓库层问题已逐项落地：

| 编号 | 问题 | 状态 |
| --- | --- | --- |
| L-1 | 发布 workflow 执行外部脚本、无哈希校验 | workflow 已整体删除，不存在自动化发布链路 |
| L-2 | 组件下载只验魔数、proot 钉 `latest` | 全路径强制 sha256，版本目录钉死 |
| L-3 | `allowBackup="true"` 会把容器内容备份出去 | `false` + 两套备份规则全排除 |
| L-4 | 原生库打包方式未显式声明 | `extractNativeLibs` + `useLegacyPackaging` |
| L-5 | 归档解压无穿越与体积防护 | 纯字符串路径归一 + 解压总量上限 |
| L-6 | 容器绑定宿主 `/proc` | 不再绑定，交 proot 伪实现 |
| L-7 | 会话工作目录取 `user.dir` | 改为调用方显式传入可写目录 |
| L-8 | wrapper 无哈希、镜像源置前 | `distributionSha256Sum` + `google()` / `mavenCentral()` 优先 |
| L-9 | 终端每行全量重排版（O(n²)） | 50 ms 合并渲染 + 20 万字符上限 |
| L-10 | 两份重复下载实现 | 合并为单份，删除 `ComponentDownloader.kt` |
| L-11 | `releases-plan.json` 暴露控制面 | 删除 |
| LW-2 | `_plan.json` 可被塞入海量条目拖死 CI | 已无 CI；手动跑脚本时仍做条数与长度校验 |
| LW-3 | tag / name 未校验 | 正则与长度校验 |
| LW-4 | 兜底下载只看 gzip 魔数 | 配合 sha256 校验 |
| LW-5 | token 出现在 argv（`ps` 可见） | 写入 600 权限配置文件，不进军行 |

## 能力边界

- 本地起一个 Alpine 环境：装包、跑脚本、改文件、写代码。
- 数据放应用私有目录与公共日志目录，不申请宽泛存储权限。
- **做不到**：本地跑完整 Windows（ARM64 没有可用 Windows 内核/驱动，也没有 KVM）；UE5 / DX12 大作；带内核反作弊的联机游戏；桌面级体验。

## 关于 minSdk 26 与 targetSdk 28

- **minSdk 26**：代码里用 `java.nio.file.Files.isSymbolicLink / readSymbolicLink`、`File#toPath`、`Process#isAlive` 等接口，它们在 API 26 才进 Android。留在 24 会在 Android 7.x 上 `NoSuchMethodError` 崩溃（`lintDebug` 会直接报 21 个 NewApi error）。
- **targetSdk 28**：Android 10 起，targetSdk ≥ 29 的应用私有目录以 `noexec` 挂载，容器内二进制无法 `exec`（退出码 126）。因此刻意固定在 28，`lint` 里的 `ExpiredTargetSdkVersion` 已按此理由关闭。本应用侧载分发，不上架商店。

## 合规边界

- 只提供通用 Linux 兼容环境与转译接入框架。
- 不提供、不移植、不运行任何作弊器、外挂、内存修改器或反作弊绕过手段。
- 使用 Wine 运行的程序须为你拥有合法授权的软件。

## 许可

仅供学习与个人合法使用。第三方组件遵循各自许可：QEMU 为 GPL-2.0，Alpine 及其收录包各按自身许可。
