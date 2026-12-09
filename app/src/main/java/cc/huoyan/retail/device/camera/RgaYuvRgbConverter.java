package cc.huoyan.retail.device.camera;

import android.graphics.Rect;
import android.media.Image;
import android.os.Build;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Camera2 平面直接转 RGB 的可选硬件后端；每个采集会话独占收益判定。
 */
final class RgaYuvRgbConverter implements AutoCloseable {
    /**
     * 库加载和全进程停用状态的互斥锁。
     */
    private static final Object LOAD_LOCK = new Object();
    /**
     * 未判定、可用和停用三种后端状态。
     */
    private static final int UNKNOWN = 0, AVAILABLE = 1, UNAVAILABLE = 2;
    /**
     * 进程内硬件可用性，失败后不反复加载。
     */
    private static volatile int backend = UNKNOWN;
    /**
     * 只有成功加载原生桥后才允许尝试资源清理。
     */
    private static volatile boolean loaded;
    /**
     * 每种实际相机布局比较 CPU/RGA 的帧数。
     */
    private static final int PROBE_FRAMES = 3;
    /**
     * 最近一次相机尺寸、步长、裁图和旋转的快照。
     */
    private int[] layout;
    /**
     * 当前布局是否值得使用硬件的判定。
     */
    private int decision;
    /**
     * 当前布局已经比较的实际帧数。
     */
    private int probes;
    /**
     * 两种后端的累计完整转换时间，不包含库加载。
     */
    private long cpuNanos, rgaNanos;

    /**
     * 在 Image 有效期内同步读完三个平面，交付独立 RGB 数组。
     */
    byte[] toRgb(Image.Plane[] planes, Rect crop, int rotation) {
        ByteBuffer y = planes[0].getBuffer(), u = planes[1].getBuffer(), v = planes[2].getBuffer();
        int ys = planes[0].getRowStride(), yp = planes[0].getPixelStride();
        int us = planes[1].getRowStride(), up = planes[1].getPixelStride();
        int vs = planes[2].getRowStride(), vp = planes[2].getPixelStride();
        int width = crop.width(), height = crop.height();
        if (Looper.myLooper() == Looper.getMainLooper()
                || !eligible(y, ys, yp, u, us, up, v, vs, vp, crop, rotation)
                || !available()) {
            return cpu(y, ys, yp, u, us, up, v, vs, vp, crop, rotation);
        }
        int[] next = {crop.left, crop.top, width, height, rotation, ys, yp, us, up, vs, vp};
        if (!Arrays.equals(layout, next)) {
            layout = next;
            decision = UNKNOWN;
            probes = 0;
            cpuNanos = rgaNanos = 0;
        }
        if (decision == UNAVAILABLE) return cpu(y, ys, yp, u, us, up, v, vs, vp, crop, rotation);
        if (decision == AVAILABLE) {
            byte[] rgb = hardware(y, ys, yp, u, us, up, v, vs, vp, crop, rotation);
            return rgb != null ? rgb : cpu(y, ys, yp, u, us, up, v, vs, vp, crop, rotation);
        }

        // 前三帧交替先后顺序，计入 JNI、排布、硬件同步及紧凑输出，不把懒加载算成转换收益。
        byte[] reference, candidate;
        long start = System.nanoTime();
        if ((probes & 1) == 0) {
            reference = cpu(y, ys, yp, u, us, up, v, vs, vp, crop, rotation);
            cpuNanos += System.nanoTime() - start;
            start = System.nanoTime();
            candidate = hardware(y, ys, yp, u, us, up, v, vs, vp, crop, rotation);
            rgaNanos += System.nanoTime() - start;
        } else {
            candidate = hardware(y, ys, yp, u, us, up, v, vs, vp, crop, rotation);
            rgaNanos += System.nanoTime() - start;
            start = System.nanoTime();
            reference = cpu(y, ys, yp, u, us, up, v, vs, vp, crop, rotation);
            cpuNanos += System.nanoTime() - start;
        }
        if (!equivalent(reference, candidate)) {
            decision = UNAVAILABLE;
            release();
            Log.w("识物相机", "Camera2原尺寸RGA候选未通过RGB比较，继续使用原平面转换");
        } else if (++probes == PROBE_FRAMES) {
            // 只保留实测至少节省 20% 的布局；小画面和收益不足时不持续增加硬件排布开销。
            decision = rgaNanos < cpuNanos * 4 / 5 ? AVAILABLE : UNAVAILABLE;
            Log.i("识物相机", "Camera2原尺寸RGA候选" + (decision == AVAILABLE ? "启用" : "停用")
                    + "，尺寸=" + width + "x" + height + "，旋转=" + rotation
                    + "，CPU总耗时ns=" + cpuNanos + "，RGA总耗时ns=" + rgaNanos);
            if (decision == UNAVAILABLE) release();
        }
        // 探测帧继续交付原输出，比较或收益判定不改变现有帧契约。
        return reference;
    }

    /**
     * CPU 直接平面转换，作为不支持硬件时的当前实现。
     */
    private static byte[] cpu(ByteBuffer y, int ys, int yp, ByteBuffer u, int us, int up,
                              ByteBuffer v, int vs, int vp, Rect crop, int rotation) {
        return YuvRgbConverter.toRgb(y, ys, yp, u, us, up, v, vs, vp,
                crop.left, crop.top, crop.width(), crop.height(), rotation);
    }

    /**
     * 仅将满足硬件对齐和像素范围条件的相机平面交给 JNI。
     */
    private static boolean eligible(ByteBuffer y, int ys, int yp, ByteBuffer u, int us, int up,
                                    ByteBuffer v, int vs, int vp, Rect crop, int rotation) {
        int width = crop.width(), height = crop.height();
        return width > 0 && height > 0 && width <= CameraFrame.MAX_RGB_EDGE
                && height <= CameraFrame.MAX_RGB_EDGE
                && (long) width * height >= 320 * 240
                && (long) width * height <= CameraFrame.MAX_RGB_PIXELS
                && crop.left >= 0 && crop.top >= 0
                && ((crop.left | crop.top | width | height) & 1) == 0
                && (rotation == 0 || rotation == 90 || rotation == 180 || rotation == 270)
                && planeFits(y, ys, yp, crop.left, crop.top, width, height)
                && planeFits(u, us, up, crop.left / 2, crop.top / 2, width / 2, height / 2)
                && planeFits(v, vs, vp, crop.left / 2, crop.top / 2, width / 2, height / 2);
    }

    /**
     * 最后一像素必须落在原缓冲 limit 内，不假设末行包含 padding。
     */
    private static boolean planeFits(ByteBuffer plane, int rowStride, int pixelStride,
                                     int left, int top, int width, int height) {
        if (plane == null || !plane.isDirect() || rowStride <= 0 || pixelStride <= 0) return false;
        long rowEnd = ((long) left + width - 1) * pixelStride + 1;
        long end = (long) plane.position() + ((long) top + height - 1) * rowStride + rowEnd;
        return rowEnd <= rowStride && end <= plane.limit();
    }

    /**
     * 原生层同步借用直接缓冲；失败不交付任何部分输出。
     */
    private static byte[] hardware(ByteBuffer y, int ys, int yp, ByteBuffer u, int us, int up,
                                   ByteBuffer v, int vs, int vp, Rect crop, int rotation) {
        try {
            byte[] output = new byte[crop.width() * crop.height() * 3];
            // 只在 Image 仍打开时同步借用平面；JNI 不修改 position/limit，不跨帧保存地址。
            int result = nativeConvert(y, y.position(), y.limit(), ys, yp,
                    u, u.position(), u.limit(), us, up, v, v.position(), v.limit(), vs, vp,
                    crop.left, crop.top, crop.width(), crop.height(), rotation, output);
            if (result == 1 && backend != UNAVAILABLE) return output;
        } catch (LinkageError | RuntimeException | OutOfMemoryError ignored) {
            // 缺库、驱动拒绝或分配失败，不能交付部分写入的结果。
        }
        disable();
        return null;
    }

    /**
     * 首次后台加载自带库并检查颜色和方向，不调用设备系统库。
     */
    private static boolean available() {
        if (backend != UNKNOWN) return backend == AVAILABLE;
        synchronized (LOAD_LOCK) {
            if (backend != UNKNOWN) return backend == AVAILABLE;
            if (Build.VERSION.SDK_INT < 23 || !Process.is64Bit()
                    || Build.SUPPORTED_ABIS.length == 0 || !"arm64-v8a".equals(Build.SUPPORTED_ABIS[0])) {
                backend = UNAVAILABLE;
                return false;
            }
            try {
                // 独立库名避免误加载仅有 NV21 入口的其他项目桥；不查找系统或 vendor 库。
                System.loadLibrary("huoyan_camera_rga");
                loaded = true;
                if (selfCheck() && backend == UNKNOWN) {
                    backend = AVAILABLE;
                    return true;
                }
            } catch (LinkageError | RuntimeException | OutOfMemoryError ignored) {
                // 非 Rockchip、缺库或色序不符只停用本进程可选后端。
            }
            disable();
            return false;
        }
    }

    /**
     * 用带偏移、步长和裁图的合成平面验证四种旋转与色序。
     */
    private static boolean selfCheck() {
        int[] ys = {16, 235, 81, 41}, us = {128, 128, 90, 240}, vs = {128, 128, 240, 110};
        Rect crop = new Rect(2, 2, 66, 34);
        for (int pixelStride = 1; pixelStride <= 2; pixelStride++) {
            int yStride = 68 * pixelStride + 13, uvStride = 34 * pixelStride + 7;
            ByteBuffer y = ByteBuffer.allocateDirect(7 + 36 * yStride);
            ByteBuffer u = ByteBuffer.allocateDirect(5 + 18 * uvStride);
            ByteBuffer v = ByteBuffer.allocateDirect(9 + 18 * uvStride);
            y.position(7);
            u.position(5);
            v.position(9);
            for (int row = 0; row < 36; row++) {
                for (int col = 0; col < 68; col++) {
                    int patch = (row >= 18 ? 2 : 0) + (col >= 34 ? 1 : 0);
                    y.put(7 + row * yStride + col * pixelStride, (byte) ys[patch]);
                }
            }
            for (int row = 0; row < 18; row++) {
                for (int col = 0; col < 34; col++) {
                    int patch = (row >= 9 ? 2 : 0) + (col >= 17 ? 1 : 0);
                    u.put(5 + row * uvStride + col * pixelStride, (byte) us[patch]);
                    v.put(9 + row * uvStride + col * pixelStride, (byte) vs[patch]);
                }
            }
            // limit 恰好止于 crop 最后一个样本，不依赖末行 padding 或额外可读字节。
            y.limit(7 + 33 * yStride + 65 * pixelStride + 1);
            u.limit(5 + 16 * uvStride + 32 * pixelStride + 1);
            v.limit(9 + 16 * uvStride + 32 * pixelStride + 1);
            for (int rotation = 0; rotation < 360; rotation += 90) {
                byte[] reference = cpu(y, yStride, pixelStride, u, uvStride, pixelStride,
                        v, uvStride, pixelStride, crop, rotation);
                byte[] candidate = hardware(y, yStride, pixelStride, u, uvStride, pixelStride,
                        v, uvStride, pixelStride, crop, rotation);
                if (!equivalent(reference, candidate) || y.position() != 7
                        || u.position() != 5 || v.position() != 9) return false;
            }
        }
        return true;
    }

    /**
     * 只允许硬件定点系数带来的四级颜色差，不忽略图像尺寸。
     */
    private static boolean equivalent(byte[] reference, byte[] candidate) {
        if (candidate == null || reference.length != candidate.length) return false;
        // BT.601 limited 保持原转换语义，允许硬件定点系数的最多 4 级舍入差。
        for (int i = 0; i < reference.length; i++)
            if (Math.abs((reference[i] & 255) - (candidate[i] & 255)) > 4) return false;
        return true;
    }

    /**
     * 硬件错误后全进程停用，后续帧直接使用 CPU 平面转换。
     */
    private static void disable() {
        synchronized (LOAD_LOCK) {
            if (backend == UNAVAILABLE) return;
            backend = UNAVAILABLE;
            release();
            Log.w("识物相机", "Camera2原尺寸RGA后端不可用，继续使用原平面转换");
        }
    }

    /**
     * 只清理本桥自有的 staging，原生互斥锁保护并行使用。
     */
    private static void release() {
        if (!loaded) return;
        try {
            nativeRelease();
        } catch (LinkageError | RuntimeException ignored) {
            // 释放失败也不能阻断相机关闭或 CPU 回退。
        }
    }

    /**
     * 由采集线程在会话退休后调用，不保存下一会话的输入地址。
     */
    @Override
    public void close() {
        release();
    }

    /**
     * 直接读取三个平面，保持原尺寸并将结果旋转成紧凑 RGB888。
     */
    private static native int nativeConvert(ByteBuffer y, int yPosition, int yLimit, int yRowStride, int yPixelStride,
                                            ByteBuffer u, int uPosition, int uLimit, int uRowStride, int uPixelStride,
                                            ByteBuffer v, int vPosition, int vLimit, int vRowStride, int vPixelStride,
                                            int left, int top, int width, int height, int rotation, byte[] output);

    /**
     * 释放当前进程本桥的可重建缓存。
     */
    private static native void nativeRelease();
}
