package cc.huoyan.sdk.client;

import android.graphics.Bitmap;

import java.io.ByteArrayOutputStream;
import java.util.Objects;

/**
 * 调用方图像快照；创建时复制字节，无硬件、文件或共享内存句柄，可跨请求复用。
 */
public final class SdkImage {
    public static final int FORMAT_RGB888 = 1;
    public static final int FORMAT_JPEG = 2;
    public static final int FORMAT_PNG = 3;
    /**
     * SDK 的 SharedMemory/WS binary 有效图像字节上限。
     */
    public static final int MAX_TRANSPORT_BYTES = 32 * 1024 * 1024;
    /**
     * 识别图像单边解码上限，与 SDK 壳 WS 图像入口保持一致。
     */
    public static final int MAX_IMAGE_EDGE = 4096;
    /**
     * RGB 快照上限；限制在转换为 Bitmap/JPEG 前，避免超大临时分配。
     */
    public static final int MAX_IMAGE_PIXELS = 8 * 1024 * 1024;
    private final byte[] bytes;
    private final int width;
    private final int height;
    private final int format;

    private SdkImage(byte[] bytes, int width, int height, int format) {
        if (bytes.length > MAX_TRANSPORT_BYTES)
            throw new IllegalArgumentException("图像超过 32 MiB 传输上限");
        if (width < 0 || height < 0 || (width == 0) != (height == 0)
                || width > MAX_IMAGE_EDGE || height > MAX_IMAGE_EDGE
                || width > 0 && (long) width * height > MAX_IMAGE_PIXELS)
            throw new IllegalArgumentException("图像尺寸超过 SDK 处理上限");
        this.bytes = bytes.clone();
        this.width = width;
        this.height = height;
        this.format = format;
    }

    /**
     * 构造紧凑 RGB888 帧，创建时复制调用方数据。
     */
    public static SdkImage rgb888(byte[] bytes, int width, int height) {
        Objects.requireNonNull(bytes, "图像字节不能为空");
        long pixels = (long) width * height;
        if (width <= 0 || height <= 0 || width > MAX_IMAGE_EDGE || height > MAX_IMAGE_EDGE
                || pixels > MAX_IMAGE_PIXELS || pixels > Integer.MAX_VALUE / 3
                || bytes.length != pixels * 3) {
            throw new IllegalArgumentException("RGB888 长度必须等于 width*height*3");
        }
        return new SdkImage(bytes, width, height, FORMAT_RGB888);
    }

    /**
     * 构造 JPEG/PNG 字节快照；未知宽高传 0，由 SDK 解码。
     */
    public static SdkImage encoded(byte[] bytes, int width, int height, int format) {
        Objects.requireNonNull(bytes, "图像字节不能为空");
        if (bytes.length == 0 || width < 0 || height < 0
                || (format != FORMAT_JPEG && format != FORMAT_PNG)) {
            throw new IllegalArgumentException("需要非空 JPEG/PNG 字节及非负尺寸");
        }
        return new SdkImage(bytes, width, height, format);
    }

    /**
     * 从调用方位图提取 RGB888；不裁剪、旋转或回收位图。
     */
    public static SdkImage rgb888(Bitmap bitmap) {
        requireBitmap(bitmap);
        int width = bitmap.getWidth(), height = bitmap.getHeight();
        long count = (long) width * height;
        if (width > MAX_IMAGE_EDGE || height > MAX_IMAGE_EDGE || count > MAX_IMAGE_PIXELS)
            throw new IllegalArgumentException("位图尺寸超过 SDK 处理上限");
        int[] pixels = new int[(int) count];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        byte[] rgb = new byte[pixels.length * 3];
        for (int i = 0; i < pixels.length; i++) {
            rgb[i * 3] = (byte) (pixels[i] >> 16);
            rgb[i * 3 + 1] = (byte) (pixels[i] >> 8);
            rgb[i * 3 + 2] = (byte) pixels[i];
        }
        return new SdkImage(rgb, width, height, FORMAT_RGB888);
    }

    /**
     * 在工作线程将位图编码为 JPEG，默认质量 90，超限时逐级降低质量。
     */
    public static SdkImage jpeg(Bitmap bitmap) {
        requireBitmap(bitmap);
        int width = bitmap.getWidth(), height = bitmap.getHeight();
        if (width > MAX_IMAGE_EDGE || height > MAX_IMAGE_EDGE || (long) width * height > MAX_IMAGE_PIXELS)
            throw new IllegalArgumentException("位图尺寸超过 SDK 处理上限");
        return new SdkImage(encodeJpeg(bitmap), width, height, FORMAT_JPEG);
    }

    /**
     * 限制编码输出和重试次数，避免超限图片占满 WS 发送队列。
     */
    private static byte[] encodeJpeg(Bitmap bitmap) {
        BoundedOutputStream output = new BoundedOutputStream();
        for (int quality = 90; quality >= 40; quality -= 10) {
            boolean encoded = bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output);
            if (!output.overflow) {
                if (!encoded || output.size() == 0) throw new IllegalArgumentException("位图 JPEG 编码失败");
                return output.toByteArray();
            }
            output.reset();
            output.overflow = false;
        }
        throw new IllegalArgumentException("JPEG 压缩后仍超过 32 MiB 传输上限");
    }

    /**
     * 一旦超限即丢弃后续数据，避免依赖原生编码方法传播 Java 异常。
     */
    private static final class BoundedOutputStream extends ByteArrayOutputStream {
        /** 仅由本次编码线程读取和重置。 */
        private boolean overflow;

        /** 写入单字节，超限后只记录状态。 */
        @Override
        public synchronized void write(int value) {
            writeIfFits(1);
            if (!overflow) super.write(value);
        }

        /** 写入一个数据块，超限后只记录状态。 */
        @Override
        public synchronized void write(byte[] bytes, int offset, int length) {
            writeIfFits(length);
            if (!overflow) super.write(bytes, offset, length);
        }

        /** 判断新数据块是否还能写入当前图片。 */
        private void writeIfFits(int incomingBytes) {
            if (count > MAX_TRANSPORT_BYTES - incomingBytes) overflow = true;
        }
    }

    private static void requireBitmap(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled())
            throw new IllegalArgumentException("位图不能为空或已回收");
    }

    /**
     * 获取独立字节副本，修改副本不影响图像快照。
     */
    public byte[] getBytes() {
        return bytes.clone();
    }

    /**
     * 获取像素宽度，编码图片允许为 0。
     */
    public int getWidth() {
        return width;
    }

    /**
     * 获取像素高度，编码图片允许为 0。
     */
    public int getHeight() {
        return height;
    }

    /**
     * 获取图像格式。
     */
    public int getFormat() {
        return format;
    }

    /**
     * 获取实际字节数。
     */
    public int getSize() {
        return bytes.length;
    }
}
