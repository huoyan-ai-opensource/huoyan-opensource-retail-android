package cc.huoyan.retail.device.camera;

import cc.huoyan.retail.recognition.FrameChangeGate;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * 直接验证 RGB888 亮度采样和门控，纯 Java 不分配 Bitmap。
 */
public class CompareImageTest {
    /**
     * 相同画面保持相同哈希，亮暗结构翻转产生足够位变化。
     */
    @Test
    public void consecutiveCameraFramesDriveHammingGate() {
        byte[] first = new byte[192], changed = new byte[192];
        for (int i = 0; i < 64; i++) {
            for (int channel = 0; channel < 3; channel++) {
                first[i * 3 + channel] = (byte) (i < 32 ? 32 : 220);
                changed[i * 3 + channel] = (byte) (i < 32 ? 220 : 32);
            }
        }
        String before = CompareImage.frameHash(new CameraFrame(first, 8, 8, 1));
        String after = CompareImage.frameHash(new CameraFrame(changed, 8, 8, 1));
        FrameChangeGate gate = new FrameChangeGate();
        assertFalse(gate.accept(before, 4));
        assertFalse(gate.accept(before, 4));
        assertTrue(gate.accept(after, 4));
        assertTrue("本轮启动后静止帧继续放行", gate.accept(after, 4));
    }

    /**
     * 相同亮度结构的不同 RGB 色彩不改变比较哈希。
     */
    @Test
    public void chromaDoesNotChangeLuminanceHash() {
        byte[] first = new byte[192], changed = new byte[192];
        for (int i = 0; i < 64; i++) {
            first[i * 3] = (byte) 150;
            changed[i * 3 + 1] = (byte) 77;
        }
        assertEquals(CompareImage.frameHash(new CameraFrame(first, 8, 8, 1)),
                CompareImage.frameHash(new CameraFrame(changed, 8, 8, 1)));
    }

    /**
     * 无效帧在发布前拒绝，不让不完整 RGB 进入门控。
     */
    @Test
    public void invalidFrameHasNoHash() {
        assertThrows(IllegalArgumentException.class, () -> new CameraFrame(new byte[10], 8, 8, 1));
        assertThrows(IllegalArgumentException.class, () -> new CameraFrame(null, 8, 8, 1));
        assertThrows(IllegalArgumentException.class, () -> new CameraFrame(new byte[192], 0, 8, 1));
    }
}
