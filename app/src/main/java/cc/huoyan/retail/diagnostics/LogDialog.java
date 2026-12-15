package cc.huoyan.retail.diagnostics;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;

import cc.huoyan.retail.R;
import cc.huoyan.retail.common.ui.BoundedDialogLayout;
import cc.huoyan.retail.common.ui.WindowUtil;


public class LogDialog extends DialogFragment {
    private final String text;

    public LogDialog(String text) {
        this.text = text;
    }

    /**
     * 日志窗口按宿主可用宽度收窄，竖屏下仍可读到整行并关闭。
     */
    @Override
    public void onStart() {
        super.onStart();
        Window window = requireDialog().getWindow();
        if (window == null) return;
        View host = requireActivity().getWindow().getDecorView();
        int width = host.getWidth();
        int height = host.getHeight();
        if (width <= 0) width = getResources().getDisplayMetrics().widthPixels;
        if (height <= 0) height = getResources().getDisplayMetrics().heightPixels;
        int inset = getResources().getDimensionPixelSize(R.dimen.dp_24);
        BoundedDialogLayout panel = (BoundedDialogLayout) requireView();
        panel.setMaxHeight(Math.min(height - inset, getResources().getDimensionPixelSize(R.dimen.dp_268)));
        window.setLayout(Math.max(1, Math.min(width - inset, getResources().getDimensionPixelSize(R.dimen.dp_472))),
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        WindowUtil.setDialogFragmentBackground(this, new ColorDrawable(Color.TRANSPARENT));
        View view = inflater.inflate(R.layout.dialog_log, container, false);
        TextView textView = view.findViewById(R.id.textView);
        if (text != null && !TextUtils.isEmpty(text)) {
            textView.setText(text);
        }
        view.findViewById(R.id.close).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                dismiss();
            }
        });
        return view;
    }
}
