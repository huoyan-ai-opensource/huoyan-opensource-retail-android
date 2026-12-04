package cc.huoyan.retail.settings;

import cc.huoyan.sdk.client.model.Capability;
import cc.huoyan.sdk.client.model.CertInfo;
import cc.huoyan.sdk.client.model.StatusSnapshot;

import java.util.concurrent.Executor;

/**
 * 授权面板只协调设备、SDK 版本与证书读取，云业务由已有云弹窗负责。
 */
final class PanelPresenter {
    /**
     * 当前页面的加载和数据出口。
     */
    interface View {
        /**
         * 由页面统一等待框展示或关闭读取过程。
         */
        void panelLoading(boolean loading);

        /**
         * 展示本次独立读取的真实快照，失败项仍为未知。
         */
        void panelLoaded(StatusSnapshot status, CertInfo cert, Capability capability);
    }

    /**
     * 不持有页面的 SDK 数据访问。
     */
    interface Data {
        /**
         * 各接口独立读取，保留已经成功的部分数据。
         */
        PanelResult panel();
    }

    /**
     * 固定一次读取的结果，避免页面混用不同请求的数据。
     */
    static final class PanelResult {
        /**
         * SDK 状态与证书有效性。
         */
        final StatusSnapshot status;
        /**
         * 证书的时间、类型与 SDK 版本。
         */
        final CertInfo cert;
        /**
         * 不依赖激活状态的 SDK 能力与版本。
         */
        final Capability capability;

        /**
         * 保存一次后台读取结果。
         */
        PanelResult(StatusSnapshot status, CertInfo cert, Capability capability) {
            this.status = status;
            this.cert = cert;
            this.capability = capability;
        }
    }

    /**
     * 当前视图，销毁时清空。
     */
    private View view;
    /**
     * SDK 后台只读执行器。
     */
    private final Executor worker;
    /**
     * 主线程交付边界。
     */
    private final Executor ui;
    /**
     * 无页面引用的数据源。
     */
    private final Data data;
    /**
     * 读取代次，迟到回执不能覆盖刷新或重建后的界面。
     */
    private int generation;

    /**
     * 注入页面、执行器与真实 SDK 读取端口。
     */
    PanelPresenter(View view, Executor worker, Executor ui, Data data) {
        this.view = view;
        this.worker = worker;
        this.ui = ui;
        this.data = data;
    }

    /**
     * 查询最新授权信息，刷新请求使上一请求的交付失效。
     */
    void refresh() {
        if (view == null) return;
        int request = ++generation;
        view.panelLoading(true);
        worker.execute(() -> {
            PanelResult result;
            try {
                result = data.panel();
            } catch (RuntimeException error) {
                result = null;
            }
            PanelResult snapshot = result;
            ui.execute(() -> {
                if (view == null || request != generation) return;
                view.panelLoading(false);
                view.panelLoaded(snapshot == null ? null : snapshot.status,
                        snapshot == null ? null : snapshot.cert,
                        snapshot == null ? null : snapshot.capability);
            });
        });
    }

    /**
     * 释放页面并丢弃所有在途只读回执。
     */
    void detach() {
        view = null;
        ++generation;
    }
}
