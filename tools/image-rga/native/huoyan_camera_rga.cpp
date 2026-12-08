#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include <mutex>

#include "im2d.h"

namespace {

constexpr size_t kAlignment = 4096;
std::mutex g_mutex;

struct Cache {
    int width = 0, height = 0, stride = 0, height_stride = 0;
    uint8_t *input = nullptr, *output = nullptr;
};

Cache g_cache;

// 仅持有本桥普通对齐内存，不保存相机平面、Java 数组或显式 RGA import 句柄。
void release_cache() {
    free(g_cache.input);
    free(g_cache.output);
    g_cache = Cache();
}

bool successful(IM_STATUS status) {
    return status == IM_STATUS_SUCCESS || status == IM_STATUS_NOERROR;
}

int ensure_cache(int width, int height) {
    if (g_cache.input != nullptr && g_cache.output != nullptr
            && g_cache.width == width && g_cache.height == height) return 1;
    release_cache();
    g_cache.width = width;
    g_cache.height = height;
    g_cache.stride = (width + 15) & ~15;
    g_cache.height_stride = (height + 15) & ~15;
    size_t pixels = static_cast<size_t>(g_cache.stride) * g_cache.height_stride;
    size_t input_bytes = (pixels + pixels / 2 + kAlignment - 1) & ~(kAlignment - 1);
    size_t output_bytes = (pixels * 3 + kAlignment - 1) & ~(kAlignment - 1);
    int allocated = posix_memalign(reinterpret_cast<void **>(&g_cache.input), kAlignment, input_bytes);
    if (allocated == 0)
        allocated = posix_memalign(reinterpret_cast<void **>(&g_cache.output), kAlignment, output_bytes);
    if (allocated != 0) {
        release_cache();
        return -11;
    }
    memset(g_cache.input, 16, pixels);
    memset(g_cache.input + pixels, 128, input_bytes - pixels);
    memset(g_cache.output, 0, output_bytes);
    return 1;
}

struct Plane {
    const uint8_t *data = nullptr;
    int row_stride = 0, pixel_stride = 0;
};

bool read_plane(JNIEnv *env, jobject buffer, int position, int limit, int row_stride, int pixel_stride,
                int left, int top, int width, int height, Plane &plane) {
    if (buffer == nullptr || position < 0 || limit < position || row_stride <= 0 || pixel_stride <= 0)
        return false;
    int64_t capacity = env->GetDirectBufferCapacity(buffer);
    const auto *address = static_cast<const uint8_t *>(env->GetDirectBufferAddress(buffer));
    int64_t row_end = (static_cast<int64_t>(left) + width - 1) * pixel_stride + 1;
    if (address == nullptr || capacity < limit || row_end > row_stride) return false;
    int64_t end = position + (static_cast<int64_t>(top) + height - 1) * row_stride + row_end;
    if (end > limit) return false;
    plane.data = address + position + static_cast<int64_t>(top) * row_stride
            + static_cast<int64_t>(left) * pixel_stride;
    plane.row_stride = row_stride;
    plane.pixel_stride = pixel_stride;
    return true;
}

int convert(JNIEnv *env, jobject y_buffer, int y_position, int y_limit, int y_stride, int y_pixel,
            jobject u_buffer, int u_position, int u_limit, int u_stride, int u_pixel,
            jobject v_buffer, int v_position, int v_limit, int v_stride, int v_pixel,
            int left, int top, int width, int height, int rotation, jbyteArray output) {
    if (output == nullptr || left < 0 || top < 0 || width <= 0 || height <= 0
            || width > 4096 || height > 4096 || ((left | top | width | height) & 1) != 0
            || (rotation != 0 && rotation != 90 && rotation != 180 && rotation != 270)) return -1;
    int64_t pixels = static_cast<int64_t>(width) * height;
    if (env->GetArrayLength(output) != pixels * 3) return -2;
    Plane y, u, v;
    if (!read_plane(env, y_buffer, y_position, y_limit, y_stride, y_pixel, left, top, width, height, y)
            || !read_plane(env, u_buffer, u_position, u_limit, u_stride, u_pixel,
                    left / 2, top / 2, width / 2, height / 2, u)
            || !read_plane(env, v_buffer, v_position, v_limit, v_stride, v_pixel,
                    left / 2, top / 2, width / 2, height / 2, v)) return -3;
    if (!successful(imcheckHeader())) return -10;
    int cache = ensure_cache(width, height);
    if (cache != 1) return cache;

    // 直接从三个有效平面复制到复用 staging，无 Java NV21 数组和逐像素 Java 颜色运算。
    for (int row = 0; row < height; row++) {
        const uint8_t *source = y.data + static_cast<int64_t>(row) * y.row_stride;
        uint8_t *target = g_cache.input + static_cast<size_t>(row) * g_cache.stride;
        // 原 CPU 先钳制 Y-16；连续 Y 单独成环，允许编译器向量化最低黑位处理。
        if (y.pixel_stride == 1) {
            for (int col = 0; col < width; col++) target[col] = source[col] < 16 ? 16 : source[col];
        } else {
            for (int col = 0; col < width; col++) {
                uint8_t value = source[static_cast<int64_t>(col) * y.pixel_stride];
                target[col] = value < 16 ? 16 : value;
            }
        }
    }
    bool interleaved = u.pixel_stride == 2 && v.pixel_stride == 2 && u.row_stride == v.row_stride;
    uintptr_t u_address = reinterpret_cast<uintptr_t>(u.data), v_address = reinterpret_cast<uintptr_t>(v.data);
    bool nv12 = interleaved && u_address + 1 == v_address;
    bool nv21 = interleaved && v_address + 1 == u_address;
    size_t chroma = static_cast<size_t>(g_cache.stride) * g_cache.height_stride;
    for (int row = 0; row < height / 2; row++) {
        const uint8_t *source_u = u.data + static_cast<int64_t>(row) * u.row_stride;
        const uint8_t *source_v = v.data + static_cast<int64_t>(row) * v.row_stride;
        uint8_t *target = g_cache.input + chroma + static_cast<size_t>(row) * g_cache.stride;
        if (nv12 || nv21) {
            // HAL 已提供相邻 UV/VU 时保留其色序，按行复制，不再次遍历拆分/重排。
            memcpy(target, nv21 ? source_v : source_u, width);
        } else {
            for (int col = 0; col < width / 2; col++) {
                target[col * 2] = source_u[static_cast<int64_t>(col) * u.pixel_stride];
                target[col * 2 + 1] = source_v[static_cast<int64_t>(col) * v.pixel_stride];
            }
        }
    }
    rga_buffer_t source = wrapbuffer_virtualaddr_t(g_cache.input, width, height,
            g_cache.stride, g_cache.height_stride, nv21 ? RK_FORMAT_YCrCb_420_SP : RK_FORMAT_YCbCr_420_SP);
    rga_buffer_t target = wrapbuffer_virtualaddr_t(g_cache.output, width, height,
            g_cache.stride, g_cache.height_stride, RK_FORMAT_RGB_888);
    source.color_space_mode = IM_YUV_TO_RGB_BT601_LIMIT;
    target.color_space_mode = IM_YUV_TO_RGB_BT601_LIMIT;
    im_rect rect = {0, 0, width, height}, empty_rect = {};
    rga_buffer_t empty = {};
    im_opt_t options = {};
    options.version = RGA_CURRENT_API_HEADER_VERSION;
    if (!successful(imcheck_t(source, target, empty, rect, rect, empty_rect, IM_SYNC))) return -15;
    // 两侧有效尺寸相同，仅执行同步颜色转换；旋转在紧凑输出拷贝时完成，不依赖驱动旋转能力。
    if (improcess(source, target, empty, rect, rect, empty_rect, -1, nullptr, &options, IM_SYNC)
            != IM_STATUS_SUCCESS) return -16;

    jbyte *bytes = env->GetByteArrayElements(output, nullptr);
    if (bytes == nullptr) return -17;
    auto *destination = reinterpret_cast<uint8_t *>(bytes);
    int output_width = rotation == 90 || rotation == 270 ? height : width;
    for (int row = 0; row < height; row++) {
        const uint8_t *from = g_cache.output + static_cast<size_t>(row) * g_cache.stride * 3;
        if (rotation == 0) {
            memcpy(destination + static_cast<size_t>(row) * width * 3, from, static_cast<size_t>(width) * 3);
            continue;
        }
        for (int col = 0; col < width; col++) {
            int out_x = rotation == 90 ? height - row - 1 : rotation == 180 ? width - col - 1 : row;
            int out_y = rotation == 90 ? col : rotation == 180 ? height - row - 1 : width - col - 1;
            memcpy(destination + (static_cast<size_t>(out_y) * output_width + out_x) * 3, from + col * 3, 3);
        }
    }
    env->ReleaseByteArrayElements(output, bytes, 0);
    return env->ExceptionCheck() ? -18 : 1;
}

} // 内部实现

extern "C" JNIEXPORT jint JNICALL
Java_cc_huoyan_retail_device_camera_RgaYuvRgbConverter_nativeConvert(JNIEnv *env, jclass,
        jobject y, jint y_position, jint y_limit, jint y_stride, jint y_pixel,
        jobject u, jint u_position, jint u_limit, jint u_stride, jint u_pixel,
        jobject v, jint v_position, jint v_limit, jint v_stride, jint v_pixel,
        jint left, jint top, jint width, jint height, jint rotation, jbyteArray output) {
    try {
        std::lock_guard<std::mutex> guard(g_mutex);
        return convert(env, y, y_position, y_limit, y_stride, y_pixel,
                u, u_position, u_limit, u_stride, u_pixel, v, v_position, v_limit, v_stride, v_pixel,
                left, top, width, height, rotation, output);
    } catch (...) {
        return -99;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_cc_huoyan_retail_device_camera_RgaYuvRgbConverter_nativeRelease(JNIEnv *, jclass) {
    try {
        std::lock_guard<std::mutex> guard(g_mutex);
        release_cache();
    } catch (...) {
        // 可选资源清理失败不能影响相机生命周期。
    }
}

extern "C" JNIEXPORT void JNICALL JNI_OnUnload(JavaVM *, void *) {
    try {
        std::lock_guard<std::mutex> guard(g_mutex);
        release_cache();
    } catch (...) {
    }
}
