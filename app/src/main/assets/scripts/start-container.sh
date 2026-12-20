#!/bin/sh
# 容器启动脚本（阶段二接入 proot 后由 ContainerManager 调用）
# 真实环境中：proot -S <rootfs> -w /root --bind /dev --bind /sys /bin/bash --login
# 注意：不绑宿主 /proc（审计 L-6），/proc 由 proot 的伪实现提供。
echo "=== LinuxBox container session ==="
echo "rootfs: ${ROOTFS_DIR:-/not-set}"
echo "type 'exit' to quit"
if [ -x /bin/bash ]; then
    exec /bin/bash --login
else
    exec /bin/sh
fi
