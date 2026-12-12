# 组件清单（外部直连，不入库）

本仓库**不托管二进制组件**。下列组件由 APK 首次运行时从公开直连源下载，落到应用私有目录。
本清单记录快照信息，仅用于核对来源、大小与校验和；源滚动更新后，以实际下载文件为准。

## 1. proot（用户态 chroot / 绑定挂载）

| 项 | 值 |
| --- | --- |
| 落地文件名 | `proot` |
| 架构 | ARM aarch64（静态链接 ELF） |
| 来源仓库 | github.com/selkies-project/proot-next |
| 资产 | Release `latest/download/proot-aarch64` |
| 快照版本 | 0.3.11 |
| 快照大小 | 7,551,168 字节 |
| 快照 SHA-256 | `dc87e02bbd233bb1739b5698bda0afe02f5f467df368486ae2af2c72a8d8823f` |
| APK 落地路径 | `filesDir/bin/proot`（下载后 chmod 755） |
| 备注 | 下载时校验 ELF 魔数 `7f 45 4c 46`；arm64 真机兼容性需实机验证 |

## 2. Alpine rootfs（Linux 根文件系统）

| 项 | 值 |
| --- | --- |
| 落地归档 | `alpine-rootfs.tar.gz`（用完即删） |
| 架构 | ARM aarch64 |
| 来源镜像 | dl-cdn.alpinelinux.org |
| 路径 | `alpine/latest-stable/releases/aarch64/alpine-minirootfs-3.25.0-aarch64.tar.gz` |
| 快照大小 | 4,043,683 字节（解压后约 8.9 MB） |
| 快照 SHA-256 | `d5b86450b26f7c28fd3a9384615e5b7054d1fb16addcabd8444478598dfb7672` |
| APK 落地路径 | 解压到 `filesDir/rootfs` |
| 备注 | 下载时校验 gzip 魔数 `1f 8b`；用 toybox `tar -xzf` 解压 |

## 阶段三组件（Box64 / Wine）

- 暂不下载、不打包。接入点见 `app/src/main/assets/scripts/install-box64-wine.sh`。
- 需在容器内自行获取 aarch64 的 Box64 与 Wine 构建；本工程不提供这些二进制。

## 校验说明

- 代码侧只做魔数校验（ELF / gzip），不强制比对上表 SHA-256，以免源滚动更新后误报失败。
- 如需严格校验，可在 `ComponentDownloader` 中按本清单哈希补充校验逻辑。
