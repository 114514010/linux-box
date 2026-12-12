#!/bin/sh
# 阶段三接入点：Box64 + Wine（仅占位脚本，未集成二进制）
#
# 本脚本在 proot 进入 Alpine 容器后于容器内运行。
# 目标：在 aarch64 Linux 容器里用 Box64 转译 x86_64，再由 Wine 加载少量合法 Win32 程序。
#
# 重要：
#  - Box64 / Wine 二进制不打进本 APK，需在容器内自行获取或编译；本工程 x86 云主机无法构建/验证 arm64 组件。
#  - 仅可运行你拥有合法授权的软件；不用于外挂、内存修改或绕过反作弊。
#  - 兼容性与性能有限，跑不动近三四年大作、DX12 或带内核反作弊的联机游戏。

set -eu

echo "=== Box64 + Wine 接入点（阶段三占位） ==="
echo "架构: $(uname -m)"
echo "WINEPREFIX: ${WINEPREFIX:-/root/.wine}"

# 1) 基础依赖（Alpine）
#    apk update
#    apk add --no-cache bash ca-certificates wget

# 2) Box64：aarch64 上的 x86_64 用户态转译器
#    需获取 Box64 的 aarch64 构建（源码编译或可信发布件），放入容器 PATH。
#    校验 ELF 后再加入 bin 目录。

# 3) Wine：aarch64 构建，配合 Box64 运行 x86_64 Windows 程序
#    前缀目录初始化： WINEPREFIX=/root/.wine wineboot --init

# 4) 运行示例（占位，命令需按实际安装的二进制调整）：
#    box64 wine program.exe

echo "占位脚本：Box64/Wine 尚未安装。完成组件准备后，按上面步骤在容器内配置。"
