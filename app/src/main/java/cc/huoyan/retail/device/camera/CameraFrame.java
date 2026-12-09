package cc.huoyan.retail.device.camera;

import android.graphics.Bitmap;
import android.graphics.Rect;

/**
 * 已转正并应用镜像的紧凑 RGB888 帧，发布后禁止修改像素。
 */
public final class CameraFrame {
    /**
     * 客户端与 SDK 共用的单边图像限制。
     */
    static final int MAX_RGB_EDGE = 4096;
    /**
     * 客户端与 SDK 共用的 RGB888 图像像素限制。
     */
    static final int MAX_RGB_PIXELS = 8 * 1024 * 1024;
    /**
     * 独占的只读像素。
     */
    private volatile byte[] rgb;
    /** WS 相机帧的原始 YUV 像素。 */
    private final byte[] nv21;
    /**
     * 规范化宽度。
     */
    private final int width;
    /**
     * 规范化高度。
     */
    private final int height;
    /**
     * 相机入口代次，切换后旧帧失效。
     */
    final long generation;

    /**
     * 包装后端交付的独立缓冲。
     */
    CameraFrame(byte[] rgb, int width, int height, long generation) {
        this(rgb, width, height, generation, false);
    }

    /** 发布独占的 RGB 或紧凑 NV21。 */
    CameraFrame(byte[] pixels, int width, int height, long generation, boolean yuv) {
        if (width <= 0 || height <= 0 || width > MAX_RGB_EDGE || height > MAX_RGB_EDGE
                || (long) width * height > MAX_RGB_PIXELS
                || pixels == null || (yuv && ((width | height) & 1) != 0)
                || pixels.length != (long) width * height * 3 / (yuv ? 2 : 1)) {
            throw new IllegalArgumentException("RGB888 帧尺寸超过 SDK 图像处理上限");
        }
        this.rgb = yuv ? null : pixels;
        this.nv21 = yuv ? pixels : null;
        this.width = width;
        this.height = height;
        this.generation = generation;
    }

    /**
     * 只读访问像素，写入前应复制。
     */
    public synchronized byte[] getRgb() {
        if (rgb == null) {
            rgb = cc.huoyan.image.RgaImage.tryRgb(nv21, width, height);
            if (rgb == null) {
                int chroma = width * height;
                java.nio.ByteBuffer data = java.nio.ByteBuffer.wrap(nv21);
                rgb = YuvRgbConverter.toRgb(data, width, 1,
                        (java.nio.ByteBuffer) data.duplicate().position(chroma + 1), width, 2,
                        (java.nio.ByteBuffer) data.duplicate().position(chroma), width, 2, 0, 0, width, height, 0);
            }
        }
        return rgb;
    }

    /** NV21 相机帧直接编码；RGB 来源由调用方使用现有位图编码。 */
    public byte[] jpegFromNv21() {
        if (nv21 == null) return null;
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        if (!new android.graphics.YuvImage(nv21, android.graphics.ImageFormat.NV21, width, height, null)
                .compressToJpeg(new Rect(0, 0, width, height), 90, output))
            throw new IllegalArgumentException("相机 JPEG 编码失败");
        return output.toByteArray();
    }

    /**
     * 包装调用方独占的 RGB 快照，不改变方向或再次复制像素。
     */
    public static CameraFrame rgb888(byte[] rgb, int width, int height) {
        return new CameraFrame(rgb, width, height, -1);
    }

    /**
     * 按有效像素矩形逐行裁剪 RGB；整图返回当前帧，保留采集代次。
     */
    public CameraFrame crop(Rect area) {
        if (area == null || area.left < 0 || area.top < 0 || area.right > width
                || area.bottom > height || area.width() <= 0 || area.height() <= 0) {
            throw new IllegalArgumentException("RGB 裁剪区域无效");
        }
        if (area.left == 0 && area.top == 0 && area.width() == width && area.height() == height)
            return this;
        if (nv21 != null && ((area.left | area.top | area.width() | area.height()) & 1) == 0) {
            int ySize = area.width() * area.height();
            byte[] result = new byte[ySize * 3 / 2];
            for (int row = 0; row < area.height(); row++)
                System.arraycopy(nv21, (area.top + row) * width + area.left, result,
                        row * area.width(), area.width());
            for (int row = 0; row < area.height() / 2; row++)
                System.arraycopy(nv21, width * height + (area.top / 2 + row) * width + area.left,
                        result, ySize + row * area.width(), area.width());
            return new CameraFrame(result, area.width(), area.height(), generation, true);
        }
        byte[] rgb = getRgb();
        byte[] result = new byte[area.width() * area.height() * 3];
        for (int row = 0; row < area.height(); row++)
            System.arraycopy(rgb, ((area.top + row) * width + area.left) * 3,
                    result, row * area.width() * 3, area.width() * 3);
        return new CameraFrame(result, area.width(), area.height(), generation);
    }

    /**
     * 仅展示或保存照片时创建 Bitmap；推理直接使用 getRgb，不经过本方法。
     */
    public Bitmap toBitmap() {
        byte[] rgb = getRgb();
        int[] colors = new int[width * height];
        for (int pixel = 0, offset = 0; pixel < colors.length; pixel++, offset += 3)
            colors[pixel] = 0xff000000 | (rgb[offset] & 255) << 16
                    | (rgb[offset + 1] & 255) << 8 | (rgb[offset + 2] & 255);
        return Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888);
    }

    /**
     * 仅扫码时生成独立亮度平面，不为识别再构造 NV21。
     */
    public byte[] luminance() {
        byte[] result = new byte[width * height];
        for (int pixel = 0; pixel < result.length; pixel++)
            result[pixel] = (byte) luminanceAt(pixel);
        return result;
    }

    /**
     * 单点亮度采样，供帧差比较使用，避免分配整图。
     */
    int luminanceAt(int pixel) {
        if (nv21 != null) return nv21[pixel] & 255;
        int offset = pixel * 3;
        return (77 * (rgb[offset] & 255) + 150 * (rgb[offset + 1] & 255)
                + 29 * (rgb[offset + 2] & 255) + 128) >> 8;
    }

    /**
     * 后端发布前按 RGB 三元组原位镜像；发布后的帧不能调用。
     */
    static void mirror(byte[] rgb, int width, int height) {
        for (int row = 0; row < height; row++) {
            for (int left = 0, right = width - 1; left < right; left++, right--) {
                int a = (row * width + left) * 3, b = (row * width + right) * 3;
                for (int channel = 0; channel < 3; channel++) {
                    byte value = rgb[a + channel];
                    rgb[a + channel] = rgb[b + channel];
                    rgb[b + channel] = value;
                }
            }
        }
    }

    /**
     * 返回图像宽度。
     */
    public int getWidth() {
        return width;
    }

    /**
     * 返回图像高度。
     */
    public int getHeight() {
        return height;
    }
}
