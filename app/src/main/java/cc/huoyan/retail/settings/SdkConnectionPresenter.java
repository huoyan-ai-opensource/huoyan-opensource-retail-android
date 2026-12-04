package cc.huoyan.retail.settings;

import cc.huoyan.retail.sdk.SdkChannelManager;
import cc.huoyan.sdk.client.HuoyanSdkClient;
import cc.huoyan.sdk.client.SdkConfig.Channel;
import cc.huoyan.sdk.client.SdkDiscovery;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * SDK 连接设置协调，保存业务通道与只读测试分别确认真实结果。
 */
final class SdkConnectionPresenter {
    /**
     * 页面展示能力。
     */
    interface View extends WsConnectionPresenter.View {
        /**
         * 切换表单并清空旧草稿测试状态。
         */
        void showChannel(Channel channel);

        /**
         * 持久化成功后展示保存通道。
         */
        void saved(String channel);

        /**
         * 展示当前本机连接的真实状态。
         */
        void aidlStatus(boolean connected);
    }

    /**
     * 当前会话与偏好访问边界，测试可注入异步连接替身。
     */
    interface Connection {
        /**
         * 返回实际已保存通道，包含设备支持性校验后的结果。
         */
        Channel channel();

        /**
         * 保存支持的实际通道，不伪装为当前设备不支持的 AIDL。
         */
        void select(Channel channel);

        /**
         * 保存已经规范化的 WS 端点。
         */
        void endpoint(String endpoint);

        /**
         * 返回当前会话客户端，通道变化后对象身份也变化。
         */
        HuoyanSdkClient client();
    }

    /**
     * 视图生命周期结束时释放。
     */
    private View view;
    /**
     * 共享的 WS 无副作用测试与发现。
     */
    private final WsConnectionPresenter ws;
    /**
     * 当前实际连接与配置访问。
     */
    private final Connection connection;
    /**
     * 本机观察与网络查询共用页面后台队列。
     */
    private final ExecutorService worker;
    /**
     * 仅交付当前观察代次的主线程回调。
     */
    private final Executor ui;
    /**
     * 当前草稿通道。
     */
    private Channel channel;
    /**
     * 可取消的本机连接观察，不持有界面。
     */
    private Future<?> localPending;
    /**
     * 主线程取消后，后台轮询和排队回执都会失效。
     */
    private volatile int localGeneration;

    /**
     * 使用现有应用会话与 SDK 探测，不改变客户端或协议。
     */
    SdkConnectionPresenter(View view, ExecutorService worker, Executor ui) {
        this(view, worker, ui, new Connection() {
            /** 返回支持性校验后的已保存通道。 */
            @Override
            public Channel channel() {
                return SdkChannelManager.getInstance().getChannel();
            }

            /** 保存实际支持通道并切换会话。 */
            @Override
            public void select(Channel channel) {
                SdkChannelManager.getInstance().setChannel(channel);
            }

            /** 持久化规范化的远程端点。 */
            @Override
            public void endpoint(String endpoint) {
                SdkChannelManager.getInstance().setWsEndpoint(endpoint);
            }

            /** 不创建临时本机连接，复用当前业务会话。 */
            @Override
            public HuoyanSdkClient client() {
                return SdkChannelManager.getInstance().getClient();
            }
        }, null);
    }

    /**
     * 注入会话与发现端口，用于验证异步连接、取消及通道支持性。
     */
    SdkConnectionPresenter(View view, ExecutorService worker, Executor ui,
                           Connection connection, WsConnectionPresenter.Discovery discovery) {
        this.view = view;
        this.worker = worker;
        this.ui = ui;
        this.connection = connection;
        ws = discovery == null ? new WsConnectionPresenter(view, worker, ui)
                : new WsConnectionPresenter(view, worker, ui, discovery);
    }

    /**
     * 当前草稿通道。
     */
    Channel channel() {
        return channel;
    }

    /**
     * 从实际持久化通道创建页面草稿。
     */
    void showCurrent() {
        changeChannel(connection.channel());
    }

    /**
     * 仅选择 WS 表单，保存之前不改变实际业务连接。
     */
    void selectLan() {
        changeChannel(Channel.WS);
    }

    /**
     * 保存后立即测试 WS 端点，本机通道观察异步连接完成。
     */
    boolean save(Channel selected, String address) {
        if (view == null) return false;
        if (selected == Channel.WS && !ws.saveAddress(address, connection::endpoint)) return false;
        connection.select(selected);
        changeChannel(connection.channel());
        connection.client().connect();
        view.saved(channel.name());
        if (channel == Channel.WS) {
            // 仅对本次 WS 输入发起测试；支持性回退不得使用未校验地址。
            if (selected == Channel.WS)
                query(false, SdkDiscovery.ipFromEndpoint(SdkDiscovery.endpointForIp(address)));
        } else connectAidl();
        return true;
    }

    /**
     * WS 测试不切换连接，本机入口按实际保存通道观察状态。
     */
    void probe(String address) {
        if (view == null) return;
        if (channel == Channel.WS) query(false, address);
        else connectAidl();
    }

    /**
     * 只观察当前 AIDL 客户端，最多等待八秒，不占用主线程。
     */
    void connectAidl() {
        cancelLocal();
        if (view == null || channel != Channel.AIDL || connection.channel() != Channel.AIDL) return;
        HuoyanSdkClient client = connection.client();
        client.connect();
        boolean connected = client.isConnected();
        view.aidlStatus(connected);
        if (connected) return;
        int request = localGeneration;
        localPending = worker.submit(() -> {
            boolean available = false;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            try {
                while (request == localGeneration && !Thread.currentThread().isInterrupted()) {
                    available = client.isConnected();
                    if (available || System.nanoTime() >= deadline) break;
                    Thread.sleep(100);
                }
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException unavailable) {
                available = false;
            }
            boolean result = available;
            ui.execute(() -> {
                if (view != null && request == localGeneration && channel == Channel.AIDL
                        && connection.channel() == Channel.AIDL && connection.client() == client)
                    view.aidlStatus(result);
            });
        });
    }

    /**
     * 执行无副作用网络查询，不在后台修改配置。
     */
    void query(boolean scan, String address) {
        ws.query(scan, address);
    }

    /**
     * 页面暂停或草稿变更时同时作废网络和本机观察。
     */
    void cancel() {
        ws.cancel();
        cancelLocal();
    }

    /**
     * 释放视图引用；已保存业务连接由应用会话继续持有。
     */
    void detach() {
        cancel();
        ws.detach();
        view = null;
    }

    /**
     * 取消前一客户端的观察，即使其忽略中断也不能交付旧回执。
     */
    private void cancelLocal() {
        ++localGeneration;
        if (localPending != null) {
            localPending.cancel(true);
            localPending = null;
        }
    }

    /**
     * 草稿切换使全部旧探测失效。
     */
    private void changeChannel(Channel channel) {
        cancel();
        this.channel = channel;
        if (view != null) view.showChannel(channel);
    }
}
