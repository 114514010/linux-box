# 组件清单（不入库）

本仓库**不托管任何二进制**。构建可用 APK 所需的素材分三类：

| 类别 | 入仓 | 落点 |
| --- | --- | --- |
| QEMU 虚拟机素材 | 否 | `app/src/main/assets/vm/` |
| Alpine rootfs | 否 | `app/src/main/assets/bundled/` |
| proot | 否 | `app/src/main/jniLibs/arm64-v8a/` |

均已在 `.gitignore` 排除（按审计 L-2：仓库只存文本与脚本，不存二进制）。

## 1. QEMU 虚拟机素材

合计 73,386,719 字节。

| 文件 | 字节 | 说明 |
| --- | --- | --- |
| `vm/bin/qemu-system-aarch64` | 30,352,224 | QEMU 9.1.2，aarch64 静态构建 |
| `vm/lib/`（52 个 .so） | 约 29.4 MB | musl loader + 依赖（libnuma / libseccomp / libbpf / liburing 等） |
| `vm/kernel/Image` | 9,675,264 | Linux 6.12.115-0-virt |
| `vm/kernel/initramfs` | 4,186,399 | 引导用 initramfs |

**`vm/lib/liburing.so.2` 是打过补丁的**：把 5 个被 qemu 引用的入口（`io_uring_queue_init` 0x1e7c、`io_uring_queue_exit` 0x1f04、`__io_uring_get_cqe` 0x2f6c、`io_uring_submit` 0x315c、`io_uring_submit_and_wait` 0x3184）各写成 `mov w0,#-38; ret`（返回 `-ENOSYS`）。原因：Android seccomp 把 `io_uring_setup`（syscall 425）列为 `KILL_PROCESS`，不屏蔽就会得到 `code=159`。

校验值：

| 项 | 值 |
| --- | --- |
| 补丁版 md5 | `0d521d421985e5b96dbe9234fc2c5db3` |
| 文件大小 | 67,400 字节（与未补丁版相同，只能用 md5 区分） |

素材内容一改，必须同步抬高 `VmManager.version`，否则已安装过的设备不会重解压（当前值 `vm-2`）。

## 2. Alpine rootfs

| 文件 | 字节 | 说明 |
| --- | --- | --- |
| `bundled/rootfs.zip` | 4,190,294 | Alpine aarch64 rootfs，已解压形态的 zip |
| `bundled/meta.txt` | 12,769 | 符号链接（`L`）与执行位（`X`）清单 |
| `bundled/list.txt` | 2,655 | 文件清单，装完逐项核对 |

不用 tar.gz 是因为 toybox tar 对 pax / 符号链接支持不稳；不用 assets 目录树逐文件复制是因为 aapt 会弄坏个别 `*.so*`。

**兜底下载源**（仅当内置缺失时启用，钉死版本目录并强制 sha256）：

| 项 | 值 |
| --- | --- |
| 路径 | `alpine/v3.25/releases/aarch64/alpine-minirootfs-3.25.0-aarch64.tar.gz` |
| SHA-256 | `d5b86450b26f7c28fd3a9384615e5b7054d1fb16addcabd8444478598dfb7672` |
| 代码位置 | `ComponentInstaller.ROOTFS_SHA256` |

## 3. proot

| 文件 | 字节 | 说明 |
| --- | --- | --- |
| `jniLibs/arm64-v8a/libproot.so` | 1,479,432 | 内置 proot，随包进 `nativeLibraryDir` 直接执行，不释放 |
| `jniLibs/arm64-v8a/libprootx.so` | 7,551,168 | proot-next 0.3.11（备用引擎） |

## 4. 阶段三组件（Box64 / Wine）

- 暂不下载、不打包。接入点见 `app/src/main/assets/scripts/install-box64-wine.sh`。
- 需在容器内自行获取 aarch64 的 Box64 与 Wine 构建；本工程不提供这些二进制。

## 校验方式

- **强制 sha256**：兜底下载必须先过 sha256 比对再落地，不符则删除临时文件并报错（`ComponentInstaller.downloadBinary` 的 `expectSha256` 参数）。审计 L-2 / LW-4 要求的“不再只验魔数”已落地。
- 魔数校验（ELF `7f 45 4c 46` / gzip `1f 8b`）仍保留，作为快速失败的前置拦截。
- 内置素材不走下载，完整性由 APK 签名保证。
