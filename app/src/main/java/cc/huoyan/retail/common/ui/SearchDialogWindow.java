package cc.huoyan.retail.common.ui;

import android.graphics.Rect;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

import androidx.fragment.app.DialogFragment;

import cc.huoyan.retail.R;

/**
 * 商品搜索弹窗的窗口约束，横竖屏共用可压缩列表的居中布局。
 */
public final class SearchDialogWindow {
    /**
     * 仅提供窗口配置，不创建实例。
     */
    private SearchDialogWindow() {
    }

    /**
     * 在弹窗 onStart 时按宿主可用区域设置尺寸，中文输入法出现时压缩列表。
     */
    public static void apply(DialogFragment fragment) {
        fragment.requireDialog().setCanceledOnTouchOutside(true);
        Window window = fragment.requireDialog().getWindow();
        if (window == null) return;
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN);
        Rect available = new Rect();
        fragment.requireActivity().getWindow().getDecorView().getWindowVisibleDisplayFrame(available);
        android.content.res.Resources resources = fragment.getResources();
        int width = available.width() > 0 ? available.width() : resources.getDisplayMetrics().widthPixels;
        int height = available.height() > 0 ? available.height() : resources.getDisplayMetrics().heightPixels;
        window.setGravity(Gravity.CENTER);
        window.setLayout(Math.max(1, Math.min(resources.getDimensionPixelSize(R.dimen.dp_472),
                        width - resources.getDimensionPixelSize(R.dimen.dp_16))),
                Math.max(1, Math.min(resources.getDimensionPixelSize(R.dimen.dp_340),
                        height - resources.getDimensionPixelSize(R.dimen.dp_24))));
    }
}
