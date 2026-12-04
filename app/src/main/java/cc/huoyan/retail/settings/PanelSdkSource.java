package cc.huoyan.retail.settings;

import static cc.huoyan.retail.data.SPManager.SP_DEVICES_ID;

import android.text.TextUtils;
import android.util.Log;

import cc.huoyan.retail.BuildConfig;
import cc.huoyan.retail.data.SPManager;
import cc.huoyan.retail.diagnostics.Logger;
import cc.huoyan.retail.sdk.SdkChannelManager;
import cc.huoyan.sdk.client.HuoyanSdkClient;
import cc.huoyan.sdk.client.model.*;

/**
 * 授权页 SDK 访问，各查询独立处理失败并保留调试日志。
 */
final class PanelSdkSource implements PanelPresenter.Data {
    /**
     * 与既有授权页一致的日志标签。
     */
    private static final String LOG_TAG = "PanelFragment";

    /**
     * 查询当前通道面板状态。
     */
    @Override
    public PanelPresenter.PanelResult panel() {
        StatusSnapshot status = null;
        CertInfo certInfo = null;
        Capability capability = null;
        HuoyanSdkClient client = SdkChannelManager.getInstance().getClient();
        if (client.isConnected()) {
            // 三个查询独立处理失败，证书不可用不能阻止 SDK 版本回显。
            try {
                capability = client.getCapabilities();
            } catch (RuntimeException error) {
                Logger.logError(LOG_TAG, error);
            }
            try {
                status = client.getStatus();
            } catch (RuntimeException error) {
                Logger.logError(LOG_TAG, error);
            }
            try {
                certInfo = client.getCertInfo();
            } catch (RuntimeException error) {
                Logger.logError(LOG_TAG, error);
            }
        }
        if (BuildConfig.DEBUG) {
            Log.d(LOG_TAG, "[Biz] panel_query status="
                    + (status != null ? status.getCode() : "na")
                    + " cert=" + (certInfo != null ? certInfo.getCode() : "na"));
        }
        // 先确认客户端身份，再更新设备资料，旧通道不能写入当前设备号。
        if (client != SdkChannelManager.getInstance().getClient())
            return new PanelPresenter.PanelResult(null, null, null);
        if (status != null && status.getCode() == 0 && !TextUtils.isEmpty(status.getDeviceId())) {
            try {
                SPManager.getInstance().putLong(SP_DEVICES_ID, Long.parseLong(status.getDeviceId()));
            } catch (NumberFormatException e) {
                Logger.logError(LOG_TAG, "设备号解析失败: " + status.getDeviceId());
            }
        }
        return new PanelPresenter.PanelResult(status, certInfo, capability);
    }
}
