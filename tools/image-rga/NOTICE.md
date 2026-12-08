# 第三方来源与许可材料

`native/include/` 是 Rockchip RGA `1.10.5_[8]` 头文件，原样复用既有收菜项目的 `app/src/main/cpp/rga/include/`，保留各文件 Rockchip Electronics Co., Ltd. 版权与 Apache License 2.0 声明。标准许可正文保存于 `licenses/Apache-2.0.txt`，取自本机 NDK 所附许可材料。

`app/src/main/jniLibs/arm64-v8a/librga.so` 原样复用同一既有收菜项目的匹配预编译库，未从设备提取、未修改二进制。原始本地随库未发现独立的二进制 LICENSE/NOTICE；这里记录实际来源，不把头文件 Apache 声明当作已经核实的预编译库再分发授权。正式发布应沿用并核实宿主原有的二进制授权及所需随附声明。

`libc++_shared.so` 来自 Android NDK `25.2.9519653` 的 `toolchains/llvm/prebuilt/windows-x86_64/sysroot/usr/lib/aarch64-linux-android/`。NDK 的完整 `toolchains/llvm/prebuilt/windows-x86_64/NOTICE` 原样保存于 `licenses/NDK-LLVM-NOTICE.txt`，包括 LLVM、libc++、libc++abi、compiler-rt 及相应历史许可；其附带的 `sources/cxx-stl/llvm-libc++abi/LICENSE.TXT` 原样保存于 `licenses/LLVM-libcxxabi-LICENSE.txt`。这些第三方文件沿用其原许可，不由本桥重新授权。

`RgaImage.java`、`huoyan_image_rga.cpp`、`exports.map` 与复建脚本是本轮新增的原尺寸转换桥，基于同轮已冻结的 virtual 诊断候选整理；不声明获得任何未核实的第三方权利。
