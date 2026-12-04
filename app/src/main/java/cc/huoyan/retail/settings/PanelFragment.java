package cc.huoyan.retail.settings;

import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;

import cc.huoyan.retail.BuildConfig;
import cc.huoyan.retail.R;
import cc.huoyan.retail.common.IOThreadHelper;
import cc.huoyan.retail.common.ui.BaseFragment;
import cc.huoyan.retail.common.ui.LoadingDialog;
import cc.huoyan.retail.common.ui.ToastEx;
import cc.huoyan.retail.device.DeviceUtils;
import cc.huoyan.retail.sdk.SdkPermissionGuide;
import cc.huoyan.retail.sdk.SdkChannelManager;
import cc.huoyan.retail.sdk.SdkVersionDisplay;
import cc.huoyan.sdk.client.SdkConfig;
import cc.huoyan.sdk.client.deployment.SdkShell;
import cc.huoyan.sdk.client.model.Capability;
import cc.huoyan.sdk.client.model.CertInfo;
import cc.huoyan.sdk.client.model.StatusSnapshot;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 与其他客户端一致的设备及证书面板，云业务保留在独立云服务弹窗中。
 */
public class PanelFragment extends BaseFragment implements PanelPresenter.View {
    /**
     * SDK 版本展示。
     */
    private TextView sdkVersionTv;
    /**
     * 本机通道可独立读取安装版本，局域网通道不能使用此值。
     */
    private String installedSdkVersion;
    /**
     * 证书实际有效性展示，与模型加载状态相互独立。
     */
    private TextView activeStatusTv;
    /**
     * 授权起始时间展示。
     */
    private TextView serviceStartTimeTv;
    /**
     * 授权到期时间展示。
     */
    private TextView serviceExpireTimeTv;
    /**
     * 授权类型展示。
     */
    private TextView serialTypeTv;
    /**
     * 重新读取真实证书的按钮。
     */
    private View refresh;
    /**
     * 打开统一激活码流程的按钮。
     */
    private View activate;
    /**
     * 当前视图生命周期内的只读协调者。
     */
    private PanelPresenter presenter;
    /**
     * 当前是否有授权读取请求在途，仅由主线程修改。
     */
    private boolean loading;

    /**
     * 所有入口共用统一授权布局。
     */
    @Override
    protected int getLayoutResId() {
        return R.layout.page_authorization;
    }

    /**
     * 绑定设备信息与刷新入口，不在主线程调用 SDK。
     */
    @Override
    protected void initView(View view) {
        presenter = new PanelPresenter(this, IOThreadHelper.getInstance()::post,
                new android.os.Handler(android.os.Looper.getMainLooper())::post,
                new PanelSdkSource());
        requireActivity().getSupportFragmentManager().setFragmentResultListener(
                ActivationFlowFragment.RESULT, getViewLifecycleOwner(), (key, result) -> presenter.refresh());
        activate = view.findViewById(R.id.activate);
        activate.setOnClickListener(v -> ActivationFlowFragment.open(requireActivity()));
        refresh = view.findViewById(R.id.authorizationRefresh);
        refresh.setOnClickListener(v -> presenter.refresh());
        ((TextView) view.findViewById(R.id.app_version)).setText("v" + BuildConfig.VERSION_NAME);
        ((TextView) view.findViewById(R.id.device_model)).setText(display(DeviceUtils.getPhoneType()));
        TextView hardwareSerial = view.findViewById(R.id.hardware_serial);
        hardwareSerial.setText(display(DeviceUtils.getSerialNumber()));
        hardwareSerial.setOnClickListener(v -> {
            android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
                    requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (clipboard == null) return;
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("serial", hardwareSerial.getText()));
            ToastEx.showSuccessToast(requireContext(), R.string.land_serial_copied);
        });
        sdkVersionTv = view.findViewById(R.id.sdk_version);
        if (SdkChannelManager.getInstance().getChannel() == SdkConfig.Channel.AIDL) {
            android.content.pm.PackageInfo installed = SdkShell.installedVersion(requireContext().getPackageManager());
            installedSdkVersion = installed == null ? null : installed.versionName;
        } else installedSdkVersion = null;
        sdkVersionTv.setText(display(installedSdkVersion));
        activeStatusTv = view.findViewById(R.id.active_status);
        serviceStartTimeTv = view.findViewById(R.id.service_start_time);
        serviceExpireTimeTv = view.findViewById(R.id.service_expire_time);
        serialTypeTv = view.findViewById(R.id.serial_type);
        isDataLoaded = false;
    }

    /**
     * 刷新、首次加载和激活后的重查使用同一等待框。
     */
    @Override
    public void panelLoading(boolean busy) {
        loading = busy;
        refresh.setEnabled(!busy);
        activate.setEnabled(!busy);
        refresh.setAlpha(busy ? 0.5f : 1f);
        activate.setAlpha(busy ? 0.5f : 1f);
        if (getView() != null) getView().post(this::renderLoading);
    }

    /**
     * 等待框随页面管理，重建后的无在途任务不保留遮罩。
     */
    private void renderLoading() {
        if (getView() == null) return;
        LoadingDialog dialog = (LoadingDialog) getChildFragmentManager().findFragmentByTag("authorizationLoading");
        if (!loading) {
            if (dialog != null) dialog.dismissAllowingStateLoss();
        } else if (isResumed() && !getChildFragmentManager().isStateSaved() && dialog == null) {
            dialog = new LoadingDialog(getString(R.string.sdk_authorization_loading));
            dialog.setCancelable(false);
            dialog.showNow(getChildFragmentManager(), "authorizationLoading");
        }
    }

    /**
     * 展示独立读取结果，失败时保留已取得的数据并提供刷新重试。
     */
    @Override
    public void panelLoaded(StatusSnapshot status, CertInfo cert, Capability capability) {
        boolean hasStatus = status != null && status.getCode() == 0;
        boolean hasCert = cert != null && cert.getCode() == 0;
        String version = SdkVersionDisplay.name(capability);
        if (TextUtils.isEmpty(version) && hasCert) version = cert.getSdkVersionName();
        if (version != null) version = version.trim();
        if ((TextUtils.isEmpty(version) || "unknown".equalsIgnoreCase(version) || "null".equalsIgnoreCase(version))
                && SdkChannelManager.getInstance().getChannel() == SdkConfig.Channel.AIDL)
            version = installedSdkVersion;
        sdkVersionTv.setText(display(version));
        Boolean authorized = hasStatus ? status.getCertificateValid() : null;
        activeStatusTv.setText(authorized == null ? R.string.sdk_authorization_unknown
                : authorized ? R.string.panel_activation_status_active : R.string.panel_activation_status_inactive);
        serviceStartTimeTv.setText(display(hasCert ? formatEpochSeconds(cert.getActivatedAt()) : null));
        serviceExpireTimeTv.setText(display(hasCert ? formatEpochSeconds(cert.getExpiresAt()) : null));
        serialTypeTv.setText(display(hasCert ? cert.getLicenseType() : null));
        if (!hasStatus || !hasCert) {
            String reason = !hasStatus && status != null ? status.getReason()
                    : !hasCert && cert != null ? cert.getReason() : getString(R.string.sdk_error_not_connected);
            int code = !hasStatus && status != null ? status.getCode() : cert == null ? -1 : cert.getCode();
            if (SdkPermissionGuide.showIfRequired(requireActivity(), code, reason)) return;
            ToastEx.showFailureToast(requireContext(), getString(R.string.sdk_authorization_read_failed, display(reason)));
        }
    }

    /**
     * 空值与协议 unknown 均以统一占位展示，不伪造已激活状态。
     */
    private String display(String value) {
        String text = value == null ? "" : value.trim();
        return text.isEmpty() || "unknown".equalsIgnoreCase(text) || "null".equalsIgnoreCase(text)
                ? getString(R.string.text_unavailable) : text;
    }

    /**
     * 格式化秒级时间戳，无有效时间时交由页面显示占位。
     */
    static String formatEpochSeconds(long epochSeconds) {
        if (epochSeconds <= 0 || epochSeconds > Long.MAX_VALUE / 1000) return "";
        return new SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.getDefault())
                .format(new Date(epochSeconds * 1000L));
    }

    /**
     * 页面可见时恢复当前任务的等待状态。
     */
    @Override
    public void onResume() {
        super.onResume();
        if (getView() != null) getView().post(this::renderLoading);
    }

    /**
     * 首次显示时读取真实信息，后续由刷新或激活结果显式触发。
     */
    @Override
    protected void loadData() {
        presenter.refresh();
    }

    /**
     * 释放页面引用，旧查询不能关闭新页面的等待或覆盖显示。
     */
    @Override
    public void onDestroyView() {
        presenter.detach();
        loading = false;
        refresh = null;
        activate = null;
        super.onDestroyView();
    }
}
