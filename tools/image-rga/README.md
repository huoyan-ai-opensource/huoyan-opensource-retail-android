# 原尺寸 RGA 图像转换

识物 Camera2 从 `YUV_420_888` 的三个平面直接生成原尺寸 RGB888。采集线程使用 `RgaYuvRgbConverter` 检查设备支持、颜色及转换耗时，每帧在相机图像关闭前完成同步读取。硬件不可用或该布局收益不足时，由 `YuvRgbConverter` 直接转换。USB 由 UVC 库交付 RGB888。

Camera2 专用桥由 `./tools/image-rga/build-camera.ps1` 生成 `libhuoyan_camera_rga.so`，复用下文相同的头文件和两项链接依赖。下文设备数据对应此前基于 NV21 输入的桥。

`app/src/main/java/cc/huoyan/image/RgaImage.java` 提供后台原尺寸 NV21→RGB888 / RGBA8888 硬件尝试。`tryRgb`、`tryRgba` 及同语义的 `nv21ToRgb`、`nv21ToRgba` 返回紧凑独立字节数组，失败返回 null，由调用方执行保留的 CPU 转换。输入宽高须为正偶数，最多 4000 万像素且 NV21 长度足够；不缩放、不旋转、不镜像或修改输入。

仅 API 23 及以上的真实 64 位进程尝试加载 `huoyan_image_rga`；主线程、32 位及 x86 路径不启用该后端。无 RGA、缺库或驱动失败时保持原 CPU 路径，不新增相机格式打包、SDK 连接、Service 或权限。这里不把物理板子名称当作支持证明，也不切换到设备系统或 vendor 的其他 librga。

首次有效后台请求在懒加载后以同一个 32×32 NV21 色块核对 RGB/RGBA 的黑、白、红、蓝中心值（容差 4）和 alpha=255，通过后才返回业务输出。链接、分配、硬件返回或自检失败时不返回失败缓冲，停用当前进程后端，并最多记录一次不带原生异常正文的固定警告。调用期间输入须保持稳定。`releaseCachedBuffers()` 是可选回收入口，可从已有 trim-memory 流程转交后台；不会加载未用库。

Native 通过单个进程内 mutex 串行保护对齐 staging，原尺寸有效矩形严格同宽高，执行一次同步 RGA 颜色转换。使用 `wrapbuffer_virtualaddr_t`，不使用显式 import/releasebuffer 句柄 API。尺寸或通道变化时释放旧普通内存；进程退出由 OS 回收，`JNI_OnUnload` 只补充可用时的释放，不作为正常退出保障。驱动内部映射是否残留须依据设备快照，不能从 virtual 参数推断。

## 文件与复建

- `native/huoyan_image_rga.cpp`、`native/exports.map`、`native/include/` 是对应预编译桥的完整项目内构建输入。
- `app/src/main/jniLibs/arm64-v8a/` 保存桥、匹配的 librga `1.10.5_[8]` 与 NDK 25 libc++。本批仅交付 64 位三库，32 位/x86 继续原路径。
- `NOTICE.md` 与 `licenses/` 保存来源与本地实际许可材料，不将头文件许可冒充二进制授权已核实。
- `consumer-rules.pro` 提供固定 JNI 名称的保留规则；当前工程 minify=false，未来启用混淆时由宿主显式接入，不能只复制库而漏掉规则。

在 Windows PowerShell 执行 `./tools/image-rga/build.ps1`。脚本固定使用 `D:/AndroidSDK/ndk/25.2.9519653`，读取本项目内头文件与匹配依赖；无旧工程绝对路径、不下载工具链、不生成项目内中间报告。输出为正式 `app/src/main/jniLibs/arm64-v8a/libhuoyan_image_rga.so`。编译参数为 API 21 / C++17 / O3 / hidden / Werror，version script 仅公开两个 JNI 方法与 `JNI_OnUnload`。桥使用 16KiB 链接页对齐，不据此宣称全部预编译依赖已完成 16KiB 页设备验收。

已交付三库 SHA-256：

| 文件 | SHA-256 |
| --- | --- |
| libhuoyan_image_rga.so | `69120FB7EE4AE824B74D53F7473D474C81C31E96CB25CED8D2D616B0B8274310` |
| librga.so | `E0BE2934482AE780DBC2CD803A36730348C1C575D632CDE2D1E3CDCF62C945F7` |
| libc++_shared.so | `33F661FC80C90913FE365A2BB6EE0BB7ED4C01B9C797FCECF1E60070E00019D6` |

## 本批设备核对

2026-12-08，023D（RK3566）与 3576U（RK3576）以普通 App UID 实测，1280×720 RGB 与 910×676 RGBA 均保持原尺寸。人脸转换 20 次均值分别为 JPEG 中转 56.479/31.073 ms、RGA 12.600/7.022 ms；物料转换为 48.625/27.469 ms、RGA 9.919/6.100 ms。后者对照包含输出打包，不能把全部差值当作只需要 Bitmap 的净收益。

实际 JAR 2.1.3 的 AIDL/WS 检测、识别各 20 次，两台共 160 次全部调用及预期结果通过。正式桥连续约三分钟，两机分别 8932/12842 次返回成功；每场景抽查颜色及 CRC 稳定，没有新增驱动会话条目。实际生产 Java 转换入口另通过两种原尺寸、RGBA 位图色序、源图不变、主线程绕过、硬件停用后 CPU/RenderScript 回退及双线程转换核对。四个接入项目 assembleDebug 通过，APK 内 ELF 的运行段与受测库一致；AGP 正常去除调试符号。

测试只覆盖当前两台 64 位设备及约三分钟连续运行，不等于其他设备或无限期运行已验收。023D 最初被弃用的显式 import 诊断方案留下 10 个驱动条目，正式 virtual 方案没有新增；没有通过重启 SDK/驱动掩盖此限制。中间证据在工作区 `codexFile/sdk-persistent-connection-20261208/rga-benchmark/analysis-original/`，不随本工具复制运行中的测试程序。
