#!/bin/sh
# 容器启动脚本（阶段二接入 proot 后由 ContainerManager 调用）
# 真实环境中：proot -S <rootfs> -w /root --bind /dev --bind /proc --bind /sys /bin/sh --login
echo "=== LinuxBox container session ==="
echo "rootfs: ${ROOTFS_DIR:-/not-set}"
echo "type 'exit' to quit"
exec /bin/sh --login
