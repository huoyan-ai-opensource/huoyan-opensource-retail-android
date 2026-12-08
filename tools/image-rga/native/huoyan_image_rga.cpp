#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include <mutex>

#include "im2d.h"

namespace {

constexpr int64_t kMaxPixels = 40000000;
constexpr size_t kAlignment = 4096;
std::mutex g_mutex;

struct Cache {
    int width = 0, height = 0, channels = 0;
    int stride = 0, height_stride = 0;
    size_t input_bytes = 0, output_bytes = 0;
    uint8_t *input = nullptr, *output = nullptr;
    rga_buffer_t source = {}, target = {};
};

Cache g_cache;

// 仅释放本桥持有的普通 staging；无显式导入句柄，不操作其他进程或驱动会话。
void release_cache() {
    free(g_cache.input);
    free(g_cache.output);
    g_cache = Cache();
}

size_t aligned_bytes(size_t required) {
    return (required + kAlignment - 1) & ~(kAlignment - 1);
}

bool successful(IM_STATUS status) {
    return status == IM_STATUS_SUCCESS || status == IM_STATUS_NOERROR;
}

int ensure_cache(int width, int height, int channels) {
    if (g_cache.input != nullptr && g_cache.output != nullptr
            && g_cache.width == width && g_cache.height == height
            && g_cache.channels == channels) return 1;
    release_cache();
    g_cache.width = width;
    g_cache.height = height;
    g_cache.channels = channels;
    g_cache.stride = (width + 15) & ~15;
    g_cache.height_stride = (height + 15) & ~15;
    size_t pixels = static_cast<size_t>(g_cache.stride) * g_cache.height_stride;
    g_cache.input_bytes = aligned_bytes(pixels + pixels / 2);
    g_cache.output_bytes = aligned_bytes(pixels * channels);
    if (g_cache.input_bytes > INT32_MAX || g_cache.output_bytes > INT32_MAX) {
        release_cache();
        return -2;
    }
    int allocated = posix_memalign(reinterpret_cast<void **>(&g_cache.input),
            kAlignment, g_cache.input_bytes);
    if (allocated == 0) allocated = posix_memalign(reinterpret_cast<void **>(&g_cache.output),
            kAlignment, g_cache.output_bytes);
    if (allocated != 0) {
        release_cache();
        return -11;
    }
    memset(g_cache.input, 16, pixels);
    memset(g_cache.input + pixels, 128, g_cache.input_bytes - pixels);
    memset(g_cache.output, 0, g_cache.output_bytes);
    int format = channels == 3 ? RK_FORMAT_RGB_888 : RK_FORMAT_RGBA_8888;
    // 原尺寸 virtual 地址路径；底层内部映射生命周期仍须设备验证，不能推断为无残留。
    g_cache.source = wrapbuffer_virtualaddr_t(g_cache.input, width, height,
            g_cache.stride, g_cache.height_stride, RK_FORMAT_YCrCb_420_SP);
    g_cache.target = wrapbuffer_virtualaddr_t(g_cache.output, width, height,
            g_cache.stride, g_cache.height_stride, format);
    g_cache.source.color_space_mode = IM_YUV_TO_RGB_BT601_LIMIT;
    g_cache.target.color_space_mode = IM_YUV_TO_RGB_BT601_LIMIT;
    if (g_cache.source.vir_addr != g_cache.input || g_cache.target.vir_addr != g_cache.output
            || g_cache.source.handle != 0 || g_cache.target.handle != 0
            || g_cache.source.width != width || g_cache.source.height != height
            || g_cache.target.width != width || g_cache.target.height != height) {
        release_cache();
        return -14;
    }
    return 1;
}

int convert(JNIEnv *env, jbyteArray input, int width, int height,
            jbyteArray output, int channels) {
    if (input == nullptr || output == nullptr || env->IsSameObject(input, output)
            || width <= 0 || height <= 0 || (width & 1) != 0 || (height & 1) != 0
            || width > INT32_MAX - 15 || height > INT32_MAX - 15
            || (channels != 3 && channels != 4)) return -1;
    int64_t pixels = static_cast<int64_t>(width) * height;
    if (pixels > kMaxPixels || pixels + pixels / 2 > INT32_MAX
            || pixels * channels > INT32_MAX
            || env->GetArrayLength(input) < pixels + pixels / 2
            || env->GetArrayLength(output) < pixels * channels) return -2;
    if (!successful(imcheckHeader())) return -10;
    int cache = ensure_cache(width, height, channels);
    if (cache != 1) return cache;

    jbyte *source = env->GetByteArrayElements(input, nullptr);
    if (source == nullptr) return -3;
    // ioctl 前归还 Java 输入数组；输入有效区外的 padding 仅在分配时初始化。
    for (int row = 0; row < height; row++)
        memcpy(g_cache.input + static_cast<size_t>(row) * g_cache.stride,
                source + static_cast<size_t>(row) * width, width);
    size_t padded_chroma = static_cast<size_t>(g_cache.stride) * g_cache.height_stride;
    for (int row = 0; row < height / 2; row++)
        memcpy(g_cache.input + padded_chroma + static_cast<size_t>(row) * g_cache.stride,
                source + static_cast<size_t>(pixels) + static_cast<size_t>(row) * width, width);
    env->ReleaseByteArrayElements(input, source, JNI_ABORT);

    im_rect rect = {0, 0, width, height}, empty_rect = {};
    rga_buffer_t empty = {};
    im_opt_t options = {};
    options.version = RGA_CURRENT_API_HEADER_VERSION;
    if (!successful(imcheck_t(g_cache.source, g_cache.target, empty,
            rect, rect, empty_rect, IM_SYNC))) return -15;
    // 两侧有效矩形严格同宽高，仅颜色转换；失败绝不执行原生 CPU 转换。
    IM_STATUS status = improcess(g_cache.source, g_cache.target, empty,
            rect, rect, empty_rect, -1, nullptr, &options, IM_SYNC);
    if (status != IM_STATUS_SUCCESS) return -16;

    jbyte *target = env->GetByteArrayElements(output, nullptr);
    if (target == nullptr) return -17;
    size_t packed_row = static_cast<size_t>(width) * channels;
    size_t padded_row = static_cast<size_t>(g_cache.stride) * channels;
    for (int row = 0; row < height; row++)
        memcpy(target + static_cast<size_t>(row) * packed_row,
                g_cache.output + static_cast<size_t>(row) * padded_row, packed_row);
    env->ReleaseByteArrayElements(output, target, 0);
    return env->ExceptionCheck() ? -18 : 1;
}

} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_cc_huoyan_image_RgaImage_nativeConvert(JNIEnv *env, jclass, jbyteArray input,
        jint width, jint height, jbyteArray output, jint channels) {
    try {
        std::lock_guard<std::mutex> guard(g_mutex);
        return convert(env, input, width, height, output, channels);
    } catch (...) {
        return -99;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_cc_huoyan_image_RgaImage_nativeRelease(JNIEnv *, jclass) {
    try {
        std::lock_guard<std::mutex> guard(g_mutex);
        release_cache();
    } catch (...) {
        // 可选释放失败不能向业务层传播原生异常。
    }
}

extern "C" JNIEXPORT void JNICALL JNI_OnUnload(JavaVM *, void *) {
    try {
        std::lock_guard<std::mutex> guard(g_mutex);
        release_cache();
    } catch (...) {
    }
}
