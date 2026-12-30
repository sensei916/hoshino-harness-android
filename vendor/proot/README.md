# Android PRoot

本目录存放单独执行的 Android 程序和 loader，采用 GPL-2.0-or-later，许可证见 `rootfs/proot-COPYING`。应用不链接这两个程序。上游为 [Termux PRoot](https://github.com/termux/proot/tree/ee6543334a67261d19e7023ae5eb30af5a7ad4f3)，完整源码见随交付的 `Hoshino-Harness-M4-PRoot-Sources.zip`。

Build 296 二进制在 AOSP Android 11 ARM64 动态链接器下运行 `--version` 返回 `18f1eee8`，与原仓库锁文件不同。M4 直接使用锁文件版本 `ee6543334a67261d19e7023ae5eb30af5a7ad4f3`，用 Android NDK r27d 配合 `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384` 从源码构建。`libandroid-shmem.so` 和 `libtalloc.so` 仍来自 Build 296，SHA-256 在脚本中逐项核对。

先恢复 ARM64 重建材料，安装 Android NDK 27.3.13750724、GNU make、GNU awk、readelf 和 Python 3.12。下列命令可在 Linux x86_64 上复核。`--inputs` 指向源码 ZIP 解压后的 `inputs` 目录，省略时按锁文件下载。

```sh
python3 rootfs/proot-platform.py --inputs /path/to/inputs
cmp .research/build/independent-proot/libproot.so vendor/proot/arm64-v8a/libproot.so
cmp .research/build/independent-proot/libproot-loader.so vendor/proot/arm64-v8a/libproot-loader.so
python3 rootfs/proot_assets.py
```

两次干净构建的产物 SHA-256 一致。loader 的机器码段与 Build 296 一致。头文件与链接时依赖的出处、校验值和完整编译开关见 `rootfs/proot-platform.py`。打包使用 `libtalloc.so` 这个 Android 名称，程序以独立进程运行。修改范围只涉及构建与打包流程。16 KiB ELF 段对齐不代表整个 Linux 用户态均经过 16 KiB 设备兼容性测试。
