package cc.huoyan.retail.settings;

import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Build;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import cc.huoyan.retail.R;
import cc.huoyan.retail.data.SPManager;
import cc.huoyan.sdk.client.SdkDiscovery;
import cc.huoyan.retail.common.ui.ToastEx;
import cc.huoyan.retail.common.ui.LoadingDialog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * WS 地址填写、连接测试和局域网选择，查询不改变当前连接。
 */
public final class SdkConnectionFragment extends androidx.fragment.app.Fragment implements SdkConnectionPresenter.View, PendingSettings {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private EditText address;
    private TextView status;
    private TextView probe;
    private TextView discover;
    private RecyclerView results;
    /**
     * 当前视图的发现列表，选择只回填草稿。
     */
    private AddressAdapter adapter;
    /**
     * 程序回填地址时保留当前发现列表。
     */
    private boolean changingAddress;
    /**
     * 当前 View 生命周期内的连接操作协调者。
     */
    private SdkConnectionPresenter presenter;
    private View content;

    /**
     * 创建独立 SDK 连接页，测试和探测不会修改正在使用的连接。
     */
    @NonNull
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater,
                             @Nullable ViewGroup container, @Nullable Bundle state) {
        presenter = new SdkConnectionPresenter(this, worker, ui::post);
        content = inflater.inflate(R.layout.page_sdk, container, false);
        address = content.findViewById(R.id.wsAddress);
        status = content.findViewById(R.id.wsStatus);
        probe = content.findViewById(R.id.wsProbe);
        discover = content.findViewById(R.id.wsDiscover);
        results = content.findViewById(R.id.wsResults);
        adapter = new AddressAdapter();
        results.setLayoutManager(new LinearLayoutManager(requireContext()));
        results.setAdapter(adapter);
        results.addItemDecoration(new RecyclerView.ItemDecoration() {
            /** 与其他客户端保持相同的设备行间距。 */
            @Override
            public void getItemOffsets(@NonNull android.graphics.Rect out, @NonNull View view,
                                       @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
                if (parent.getChildAdapterPosition(view) > 0)
                    out.top = getResources().getDimensionPixelSize(R.dimen.dp_3);
            }
        });
        address.setText(state == null ? SdkDiscovery.ipFromEndpoint(SPManager.getInstance().getString(
                SPManager.SP_WS_ENDPOINT)) : state.getString("address"));
        address.setContentDescription(getString(R.string.land_sdk_device_ip));
        content.findViewById(R.id.sdkAidl).setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) {
                ToastEx.showFailureToast(requireContext(), getString(R.string.sdk_local_aidl_requires_android));
                return;
            }
            presenter.save(cc.huoyan.sdk.client.SdkConfig.Channel.AIDL, address.getText().toString());
        });
        content.findViewById(R.id.sdkWs).setOnClickListener(v -> presenter.selectLan());
        presenter.showCurrent();
        if (state != null && state.getBoolean("lanSelected")) presenter.selectLan();
        probe.setOnClickListener(v -> presenter.probe(address.getText().toString()));
        discover.setOnClickListener(v -> presenter.query(true, address.getText().toString()));
        content.findViewById(R.id.confirm).setOnClickListener(v -> savePendingSettings());
        address.addTextChangedListener(new TextWatcher() {
            /** 编辑地址不修改业务连接。 */
            @Override
            public void beforeTextChanged(CharSequence value, int start, int count, int after) {
            }

            /** 地址变更后取消旧探测，避免旧结果更新新草稿。 */
            @Override
            public void onTextChanged(CharSequence value, int start, int before, int count) {
                address.setError(null);
                if (!changingAddress) {
                    presenter.cancel();
                    resetQuery();
                }
            }

            /** 编辑完成后等待用户明确保存。 */
            @Override
            public void afterTextChanged(Editable value) {
            }
        });
        return content;
    }

    /**
     * 通道变更后重置状态和按钮样式。
     */
    @Override
    public void showChannel(cc.huoyan.sdk.client.SdkConfig.Channel channel) {
        resetQuery();
        for (int id : new int[]{R.id.sdkAidl, R.id.sdkWs}) {
            TextView button = content.findViewById(id);
            boolean active = (id == R.id.sdkAidl) == (channel == cc.huoyan.sdk.client.SdkConfig.Channel.AIDL);
            button.setSelected(active);
            button.setBackgroundResource(R.drawable.sdk_tab);
            button.setTextColor(Color.parseColor(active ? "#3F3EED" : "#6E7C90"));
        }
        boolean lan = channel == cc.huoyan.sdk.client.SdkConfig.Channel.WS;
        content.findViewById(R.id.sdkLanContent).setVisibility(lan ? View.VISIBLE : View.GONE);
        content.findViewById(R.id.sdkLocalContent).setVisibility(lan ? View.GONE : View.VISIBLE);
        content.findViewById(R.id.confirm).setVisibility(lan ? View.VISIBLE : View.GONE);
        content.findViewById(R.id.sdkActions).setVisibility(lan ? View.VISIBLE : View.GONE);
        if (!lan)
            aidlStatus(cc.huoyan.retail.sdk.SdkChannelManager.getInstance().getClient().isConnected());
        address.setEnabled(lan);
        discover.setEnabled(channel == cc.huoyan.sdk.client.SdkConfig.Channel.WS);
    }

    /**
     * 释放后台探测线程。
     */
    @Override
    public void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    /**
     * 地址校验失败统一提示，保留输入以便修正。
     */
    @Override
    public void invalidAddress() {
        address.setError(getString(R.string.ws_invalid));
        ToastEx.showFailureToast(requireContext(), getString(R.string.ws_invalid));
    }

    /**
     * 显示已保存通道。
     */
    @Override
    public void saved(String channel) {
        changingAddress = true;
        address.setText(SdkDiscovery.ipFromEndpoint(SPManager.getInstance().getString(SPManager.SP_WS_ENDPOINT)));
        address.setError(null);
        changingAddress = false;
        ToastEx.showSuccessToast(requireContext(), getString(R.string.sdk_connection_saved, getString("AIDL".equals(channel) ? R.string.land_sdk_aidl : R.string.land_sdk_ws)));
    }

    /**
     * 展示本机 AIDL 的即时连接状态。
     */
    @Override
    public void aidlStatus(boolean connected) {
        ((TextView) content.findViewById(R.id.sdkLocalStatus)).setText(connected ? R.string.land_sdk_connected : R.string.sdk_connection_not_connected);
    }

    /**
     * 启动测试时清空旧发现列表并禁用重复操作。
     */
    @Override
    public void querying(boolean scan, String ip) {
        setBusy(true);
        status.setText(R.string.land_connection_untested);
        showAddresses(Collections.emptyList());
        showLoading(scan ? getString(R.string.ws_scanning) : getString(R.string.ws_testing, ip));
    }

    /**
     * 将探测结果转换为状态文案及可选择地址。
     */
    @Override
    public void queryResult(boolean scan, String ip, boolean connected, List<String> found) {
        if (!isAdded() || content == null) return;
        setBusy(false);
        showLoading(null);
        if (scan) showAddresses(found);
        else
            status.setText(connected ? R.string.land_sdk_connected : R.string.sdk_connection_not_connected);
        boolean success = scan ? !found.isEmpty() : connected;
        String message = scan ? (found.isEmpty() ? getString(R.string.ws_not_found)
                : getString(R.string.ws_found, found.size()))
                : getString(connected ? R.string.ws_test_success : R.string.ws_test_failed, ip);
        if (success) ToastEx.showSuccessToast(requireContext(), message);
        else ToastEx.showFailureToast(requireContext(), message);
    }

    /**
     * WS 草稿的测试状态与实际业务通道分开，本机区域仅展示真实 AIDL 状态。
     */
    private void resetQuery() {
        setBusy(false);
        showLoading(null);
        showAddresses(Collections.emptyList());
        cc.huoyan.retail.sdk.SdkChannelManager manager = cc.huoyan.retail.sdk.SdkChannelManager.getInstance();
        boolean connected = manager.getClient().isConnected();
        boolean lan = manager.getChannel() == cc.huoyan.sdk.client.SdkConfig.Channel.WS;
        status.setText(R.string.land_connection_untested);
        aidlStatus(!lan && connected);
    }

    /**
     * 更新发现地址，只回填输入，不保存或切换实际业务通道。
     */
    private void showAddresses(List<String> found) {
        adapter.values.clear();
        adapter.values.addAll(found);
        adapter.notifyDataSetChanged();
        results.setVisibility(found.isEmpty() ? View.GONE : View.VISIBLE);
        content.findViewById(R.id.sdkDiscoveryEmpty).setVisibility(found.isEmpty() ? View.VISIBLE : View.GONE);
    }

    /**
     * 查询过程使用统一等待框，取消后使全部旧回执失效。
     */
    private void showLoading(@Nullable String message) {
        LoadingDialog dialog = (LoadingDialog) getChildFragmentManager().findFragmentByTag("sdkConnectionLoading");
        if (message == null) {
            if (dialog != null) dialog.dismissAllowingStateLoss();
        } else if (isResumed() && !getChildFragmentManager().isStateSaved()) {
            if (dialog == null) {
                dialog = new LoadingDialog(message);
                dialog.setCancelAction(() -> {
                    presenter.cancel();
                    resetQuery();
                });
                dialog.showNow(getChildFragmentManager(), "sdkConnectionLoading");
            } else dialog.setText(message);
        }
    }

    /**
     * 查询期间禁止重复操作及保存，通道切换仍可取消查询。
     */
    private void setBusy(boolean busy) {
        probe.setEnabled(!busy);
        discover.setEnabled(!busy && presenter.channel() == cc.huoyan.sdk.client.SdkConfig.Channel.WS);
        probe.setAlpha(busy ? 0.5f : 1f);
        discover.setAlpha(busy ? 0.5f : 1f);
        content.findViewById(R.id.confirm).setEnabled(!busy);
        content.findViewById(R.id.confirm).setAlpha(busy ? 0.5f : 1f);
    }

    /**
     * 返回页面时展示真实连接，关闭重建后的旧只读等待框。
     */
    @Override
    public void onResume() {
        super.onResume();
        if (content != null) {
            resetQuery();
            presenter.connectAidl();
        }
    }

    /**
     * 页面不可见后取消只读查询，不允许后台探测回写旧视图。
     */
    @Override
    public void onPause() {
        presenter.cancel();
        showLoading(null);
        super.onPause();
    }

    /**
     * 旋转重建时保留尚未保存的地址输入。
     */
    @Override
    public void onSaveInstanceState(@NonNull Bundle state) {
        super.onSaveInstanceState(state);
        if (address == null) return;
        state.putString("address", address.getText().toString());
        state.putBoolean("lanSelected", presenter.channel() == cc.huoyan.sdk.client.SdkConfig.Channel.WS);
    }

    /**
     * 保存当前通道与地址，校验失败时不允许设置宿主退出。
     */
    @Override
    public boolean savePendingSettings() {
        return presenter != null && address != null && presenter.save(presenter.channel(), address.getText().toString());
    }

    /**
     * 通道与地址草稿未提交时，同样纳入设置页退出保护。
     */
    @Override
    public boolean hasUnsavedSettings() {
        if (address == null || presenter == null) return false;
        String saved = SdkDiscovery.ipFromEndpoint(SPManager.getInstance().getString(SPManager.SP_WS_ENDPOINT));
        return presenter.channel() != cc.huoyan.retail.sdk.SdkChannelManager.getInstance().getChannel()
                || !address.getText().toString().trim().equals(saved == null ? "" : saved);
    }

    /**
     * 离开页面时取消探测，阻止回调继续更新视图。
     */
    @Override
    public void onDestroyView() {
        presenter.detach();
        ui.removeCallbacksAndMessages(null);
        results.setAdapter(null);
        address = null;
        content = null;
        adapter = null;
        super.onDestroyView();
    }

    /**
     * 发现列表使用与收菜相同的地址行，点击只改变草稿。
     */
    private final class AddressAdapter extends RecyclerView.Adapter<AddressHolder> {
        /**
         * 主线程持有的当前设备地址列表。
         */
        private final List<String> values = new ArrayList<>();

        /**
         * 创建统一尺寸的地址行。
         */
        @NonNull
        @Override
        public AddressHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new AddressHolder((TextView) LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_ws_address, parent, false));
        }

        /**
         * 选择设备时保留列表，以高亮表示当前输入地址。
         */
        @Override
        public void onBindViewHolder(@NonNull AddressHolder holder, int position) {
            String ip = values.get(position);
            holder.text.setText(ip);
            holder.text.setActivated(ip.equals(address.getText().toString().trim()));
            holder.text.setOnClickListener(v -> {
                presenter.cancel();
                setBusy(false);
                showLoading(null);
                changingAddress = true;
                address.setText(ip);
                changingAddress = false;
                status.setText(R.string.land_connection_untested);
                notifyDataSetChanged();
            });
        }

        /**
         * 返回当前发现设备数量。
         */
        @Override
        public int getItemCount() {
            return values.size();
        }
    }

    /**
     * 当前设备行的控件持有者。
     */
    private static final class AddressHolder extends RecyclerView.ViewHolder {
        /**
         * 设备地址与选中背景的控件。
         */
        private final TextView text;

        /**
         * 绑定当前设备行。
         */
        AddressHolder(TextView text) {
            super(text);
            this.text = text;
        }
    }
}
