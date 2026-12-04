package cc.huoyan.retail.settings;

import android.app.Instrumentation;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import cc.huoyan.retail.R;
import cc.huoyan.retail.common.LocalePreferenceUtil;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;

import static org.junit.Assert.*;

/**
 * 英文 SDK 内部页横竖屏的真实布局回归，不修改业务资料或提交授权。
 */
@RunWith(AndroidJUnit4.class)
public class EnglishSdkPagesDeviceTest {
    /**
     * 当前设备桥接，所有视图操作在主线程执行。
     */
    private final Instrumentation ins = InstrumentationRegistry.getInstrumentation();
    /**
     * 仅备份本测试修改的语言键，不清空其他业务设置。
     */
    private SharedPreferences preferences;
    /**
     * 测试前的语言偏好，空值表示原本没有该键。
     */
    private String previousLanguage;

    /**
     * 进入英文显示，系统字号由外部设备脚本设置并恢复。
     */
    @Before
    public void useEnglish() {
        preferences = ins.getTargetContext().getSharedPreferences("HuoYanApplication", 0);
        previousLanguage = preferences.getString("SP_APP_LANGUAGE_CODE", null);
        ins.runOnMainSync(() -> LocalePreferenceUtil.setLanguageCode(ins.getTargetContext(), "en"));
    }

    /**
     * 恢复原语言以及键是否存在，不覆盖连接和业务资料。
     */
    @After
    public void restoreLanguage() {
        ins.runOnMainSync(() -> {
            LocalePreferenceUtil.setLanguageCode(ins.getTargetContext(),
                    previousLanguage == null ? LocalePreferenceUtil.CODE_SYSTEM : previousLanguage);
            if (previousLanguage == null)
                preferences.edit().remove("SP_APP_LANGUAGE_CODE").commit();
        });
    }

    /**
     * SDK 表单只选择草稿；关键英文操作在两个方向均可见。
     */
    @Test
    public void sdkEnglishControlsFitBothOrientations() throws Exception {
        for (int orientation : orientations()) {
            try (ActivityScenario<SettingsPageActivity> scenario = launch("sdk", orientation)) {
                scenario.onActivity(activity -> activity.findViewById(R.id.sdkWs).performClick());
                settle();
                scenario.onActivity(activity -> {
                    assertEnglish(activity.findViewById(R.id.navTitle));
                    for (int id : new int[]{R.id.sdkAidl, R.id.sdkWs, R.id.wsAddress,
                            R.id.wsProbe, R.id.wsDiscover, R.id.confirm})
                        assertFullyVisible(activity.findViewById(id));
                    assertTextFits(activity.findViewById(R.id.wsProbe));
                    assertTextFits(activity.findViewById(R.id.wsDiscover));
                    assertTextFits(activity.findViewById(R.id.confirm));
                });
                capture("sdk-" + suffix(orientation));
            }
        }
    }

    /**
     * 证书未知时照实展示；所有信息行在大字号下仍包住标签文字。
     */
    @Test
    public void authorizationEnglishRowsGrowWithFontScale() throws Exception {
        for (int orientation : orientations()) {
            try (ActivityScenario<SettingsPageActivity> scenario = launch("authorization", orientation)) {
                awaitAuthorization(scenario);
                scenario.onActivity(activity -> {
                    assertEnglish(activity.findViewById(R.id.navTitle));
                    for (int id : new int[]{R.id.app_version, R.id.sdk_version, R.id.device_model,
                            R.id.hardware_serial, R.id.active_status, R.id.service_start_time,
                            R.id.service_expire_time, R.id.serial_type}) {
                        TextView value = activity.findViewById(id);
                        ViewGroup row = (ViewGroup) value.getParent();
                        TextView label = (TextView) row.getChildAt(0);
                        assertEnglish(label);
                        assertTextFits(label);
                        assertTrue("信息行必须包住完整标签", row.getHeight() >= label.getHeight());
                    }
                    assertFullyVisible(activity.findViewById(R.id.authorizationRefresh));
                    assertFullyVisible(activity.findViewById(R.id.activate));
                });
                capture("authorization-" + suffix(orientation));
            }
        }
    }

    /**
     * 只输入未完成的草稿，检查键盘边界及真实 Activity 重建后的输入恢复。
     */
    @Test
    public void activationEnglishKeysFitAndDraftSurvivesRecreation() throws Exception {
        for (int orientation : orientations()) {
            try (ActivityScenario<SettingsPageActivity> scenario = launch("authorization", orientation)) {
                awaitAuthorization(scenario);
                scenario.onActivity(activity -> activity.findViewById(R.id.activate).performClick());
                settle();
                scenario.onActivity(activity -> {
                    ActivateCodeDialog dialog = input(activity);
                    assertNotNull(dialog);
                    View root = dialog.requireView();
                    for (char key : ActivationKeyboardInput.CHARACTERS.toCharArray())
                        assertFullyVisible(root.findViewWithTag("activation-key-" + key));
                    assertFullyVisible(root.findViewWithTag("activation-backspace"));
                    assertFullyVisible(root.findViewById(R.id.activate));
                    assertFullyVisible(root.findViewById(R.id.scan));
                    assertEnglish(root.findViewById(R.id.activate));
                    EditText edit = root.findViewById(R.id.editText);
                    edit.setText("AB12L");
                    edit.setSelection(2);
                    assertFalse(root.findViewById(R.id.activate).isEnabled());
                });
                capture("activation-" + suffix(orientation));
                scenario.recreate();
                settle();
                scenario.onActivity(activity -> {
                    ActivateCodeDialog dialog = input(activity);
                    assertNotNull(dialog);
                    EditText edit = dialog.requireView().findViewById(R.id.editText);
                    assertEquals("AB12L", edit.getText().toString());
                    assertEquals(2, edit.getSelectionStart());
                    assertTrue(dialog.requireDialog().getWindow().getAttributes().width > 0);
                    assertFullyVisible(dialog.requireView().findViewById(R.id.cancel));
                    dialog.requireView().findViewById(R.id.cancel).performClick();
                });
            }
        }
    }

    /**
     * 两个方向均使用真实活动重建与资源选择。
     */
    private int[] orientations() {
        return new int[]{ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT};
    }

    /**
     * 启动真实设置宿主，只改变该活动方向，结束时由场景关闭。
     */
    private ActivityScenario<SettingsPageActivity> launch(String page, int orientation) {
        ActivityScenario<SettingsPageActivity> scenario = ActivityScenario.launch(
                new Intent(ins.getTargetContext(), SettingsPageActivity.class).putExtra("page", page));
        scenario.onActivity(activity -> activity.setRequestedOrientation(orientation));
        settle();
        scenario.onActivity(activity -> assertEquals(orientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        ? Configuration.ORIENTATION_PORTRAIT : Configuration.ORIENTATION_LANDSCAPE,
                activity.getResources().getConfiguration().orientation));
        return scenario;
    }

    /**
     * 授权读取结束后再验收，不假造成功证书。
     */
    private void awaitAuthorization(ActivityScenario<SettingsPageActivity> scenario) {
        long deadline = SystemClock.elapsedRealtime() + 10000;
        while (SystemClock.elapsedRealtime() < deadline) {
            boolean[] ready = {false};
            scenario.onActivity(activity -> ready[0] = activity.findViewById(R.id.activate).isEnabled());
            if (ready[0]) {
                settle();
                return;
            }
            SystemClock.sleep(100);
        }
        fail("授权查询未结束");
    }

    /**
     * 查找原激活流程持有的输入弹窗，不创建测试替代页面。
     */
    private ActivateCodeDialog input(SettingsPageActivity activity) {
        androidx.fragment.app.Fragment flow = activity.getSupportFragmentManager().findFragmentByTag("modelActivation");
        return flow == null ? null : (ActivateCodeDialog) flow.getChildFragmentManager().findFragmentByTag("activateCode");
    }

    /**
     * 英文标签不能包含中文资源回退。
     */
    private void assertEnglish(TextView view) {
        assertNotNull(view);
        assertFalse(view.getText().toString(), view.getText().toString().matches("(?s).*[\\u4e00-\\u9fff].*"));
    }

    /**
     * 检查文本真实排版高度，防止固定行高裁掉第二行。
     */
    private void assertTextFits(TextView view) {
        assertNotNull(view.getLayout());
        assertTrue("文本高度被裁切：" + view.getText(), view.getLayout().getHeight()
                <= view.getHeight() - view.getCompoundPaddingTop() - view.getCompoundPaddingBottom());
    }

    /**
     * 按实际全局边界校验点击区域完整可见。
     */
    private void assertFullyVisible(View view) {
        assertNotNull(view);
        Rect bounds = new Rect();
        assertTrue(view.getGlobalVisibleRect(bounds));
        assertEquals(view.getWidth(), bounds.width());
        assertEquals(view.getHeight(), bounds.height());
    }

    /**
     * 等待布局和弹窗事务，不在主线程等待。
     */
    private void settle() {
        ins.waitForIdleSync();
        SystemClock.sleep(450);
    }

    /**
     * 图片名称保留方向和运行脚本指定的字号，便于本地视觉复核。
     */
    private String suffix(int orientation) {
        return (orientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT ? "portrait" : "landscape")
                + "-" + InstrumentationRegistry.getArguments().getString("fontLabel", "100");
    }

    /**
     * 保存真实屏幕，结束后由设备脚本统一拉取到工作区 codexFile。
     */
    private void capture(String name) throws Exception {
        File folder = new File(ins.getTargetContext().getFilesDir(), "english-sdk-page-qa");
        assertTrue(folder.isDirectory() || folder.mkdirs());
        Bitmap image = ins.getUiAutomation().takeScreenshot();
        assertNotNull(image);
        try (FileOutputStream output = new FileOutputStream(new File(folder, name + ".png"))) {
            image.compress(Bitmap.CompressFormat.PNG, 100, output);
        } finally {
            image.recycle();
        }
    }
}
