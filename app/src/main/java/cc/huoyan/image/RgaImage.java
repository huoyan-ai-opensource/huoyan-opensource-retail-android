package cc.huoyan.image;

import android.os.Build;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 原尺寸 NV21 硬件转换候选；所有可空返回均要求调用方保留原 CPU 转换路径。
 */
public final class RgaImage {
    private static final long MAX_PIXELS = 40_000_000L;
    private static final int UNKNOWN = 0;
    private static final int AVAILABLE = 1;
    private static final int UNAVAILABLE = 2;
    private static final Object LOAD_LOCK = new Object();
    private static final AtomicBoolean WARNED = new AtomicBoolean();
    private static volatile int state = UNKNOWN;
    private static volatile boolean libraryLoaded;

    private RgaImage() {
    }

    /**
     * 返回紧凑 RGB888，长度为 width*height*3；失败返回 null，不缩放、不旋转。
     */
    public static byte[] tryRgb(byte[] nv21, int width, int height) {
        return convert(nv21, width, height, 3);
    }

    /**
     * 返回紧凑 RGBA8888，长度为 width*height*4；失败返回 null，不缩放、不旋转。
     */
    public static byte[] tryRgba(byte[] nv21, int width, int height) {
        return convert(nv21, width, height, 4);
    }

    /**
     * 与 tryRgb 相同的可空别名，不在本类内部执行 CPU 回退。
     */
    public static byte[] nv21ToRgb(byte[] nv21, int width, int height) {
        return tryRgb(nv21, width, height);
    }

    /**
     * 与 tryRgba 相同的可空别名，不在本类内部执行 CPU 回退。
     */
    public static byte[] nv21ToRgba(byte[] nv21, int width, int height) {
        return tryRgba(nv21, width, height);
    }

    /**
     * 可在 trim-memory 时调用；不加载尚未使用的库，不改变既有停用状态。
     */
    public static void releaseCachedBuffers() {
        if (!libraryLoaded) return;
        try {
            nativeRelease();
        } catch (LinkageError | RuntimeException error) {
            disable();
        }
    }

    private static byte[] convert(byte[] nv21, int width, int height, int channels) {
        // 首次色块与硬件调用均同步执行；主线程不尝试本后端，交还调用方原路径。
        if (Looper.myLooper() == Looper.getMainLooper()) return null;
        int length = outputLength(nv21, width, height, channels);
        if (length == 0 || !ensureAvailable()) return null;
        try {
            byte[] output = new byte[length];
            if (nativeConvert(nv21, width, height, output, channels) == 1
                    && state == AVAILABLE) return output;
        } catch (LinkageError | RuntimeException | OutOfMemoryError error) {
            // JNI、驱动或分配失败时不将未完成的 output 交给业务层。
        }
        disable();
        return null;
    }

    private static int outputLength(byte[] nv21, int width, int height, int channels) {
        if (nv21 == null || width <= 0 || height <= 0 || (width & 1) != 0
                || (height & 1) != 0 || (channels != 3 && channels != 4)) return 0;
        long pixels = (long) width * height;
        long inputLength = pixels + pixels / 2;
        long outputLength = pixels * channels;
        if (pixels > MAX_PIXELS || inputLength > nv21.length
                || outputLength > Integer.MAX_VALUE) return 0;
        return (int) outputLength;
    }

    private static boolean ensureAvailable() {
        if (state != UNKNOWN) return state == AVAILABLE;
        synchronized (LOAD_LOCK) {
            if (state != UNKNOWN) return state == AVAILABLE;
            // 32 位仅准备编译产物，本批未经设备验证，不在生产候选中自动启用。
            if (Build.VERSION.SDK_INT < 23 || !Process.is64Bit()) {
                state = UNAVAILABLE;
                return false;
            }
            try {
                // 只加载随应用打包的固定库，不切换到设备系统中的其他 librga。
                System.loadLibrary("huoyan_image_rga");
                libraryLoaded = true;
                if (selfCheck() && state == UNKNOWN) {
                    state = AVAILABLE;
                    return true;
                }
            } catch (LinkageError | RuntimeException | OutOfMemoryError error) {
                // 缺库、无设备或色序不符只停用本进程后端，不暴露原生异常正文。
            }
            disable();
            return false;
        }
    }

    private static boolean selfCheck() {
        final int side = 32;
        final int[] ys = {16, 235, 81, 41};
        final int[] us = {128, 128, 90, 240};
        final int[] vs = {128, 128, 240, 110};
        final int[][] expected = {{0, 0, 0}, {255, 255, 255}, {254, 0, 0}, {0, 0, 255}};
        byte[] source = new byte[side * side * 3 / 2];
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                int patch = (y >= side / 2 ? 2 : 0) + (x >= side / 2 ? 1 : 0);
                source[y * side + x] = (byte) ys[patch];
            }
        }
        for (int y = 0; y < side / 2; y++) {
            for (int x = 0; x < side; x += 2) {
                int patch = (y >= side / 4 ? 2 : 0) + (x >= side / 2 ? 1 : 0);
                int offset = side * side + y * side + x;
                source[offset] = (byte) vs[patch];
                source[offset + 1] = (byte) us[patch];
            }
        }
        for (int channels = 3; channels <= 4; channels++) {
            byte[] output = new byte[side * side * channels];
            if (nativeConvert(source, side, side, output, channels) != 1) return false;
            for (int patch = 0; patch < expected.length; patch++) {
                int x = (patch % 2) * side / 2 + side / 4;
                int y = (patch / 2) * side / 2 + side / 4;
                int offset = (y * side + x) * channels;
                for (int channel = 0; channel < 3; channel++) {
                    if (Math.abs((output[offset + channel] & 255) - expected[patch][channel]) > 4)
                        return false;
                }
                if (channels == 4 && (output[offset + 3] & 255) != 255) return false;
            }
        }
        return true;
    }

    private static void disable() {
        state = UNAVAILABLE;
        if (libraryLoaded) {
            try {
                nativeRelease();
            } catch (LinkageError | RuntimeException ignored) {
                // 释放入口不可用也不能妨碍调用方回退。
            }
        }
        if (WARNED.compareAndSet(false, true)) {
            try {
                Log.w("RgaImage", "RGA图像后端不可用，本进程由调用方使用原转换路径");
            } catch (LinkageError | RuntimeException | OutOfMemoryError ignored) {
                // 日志设施异常也不能中断调用方回退。
            }
        }
    }

    private static native int nativeConvert(
            byte[] nv21, int width, int height, byte[] output, int channels);

    private static native void nativeRelease();
}
