package cc.huoyan.retail.settings;

import cc.huoyan.retail.testing.QueuedExecutor;
import cc.huoyan.sdk.client.HuoyanSdkClient;
import cc.huoyan.sdk.client.SdkConfig.Channel;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * SDK 设置的异步本机连接、WS 保存即测与取消代次回归。
 */
public class SdkConnectionPresenterTest {
    /**
     * 记录页面输出，不依赖 Android 控件。
     */
    private static final class Screen implements SdkConnectionPresenter.View {
        /**
         * 真实本机状态变化。
         */
        final List<Boolean> local = new ArrayList<>();
        /**
         * 当前显示的草稿通道。
         */
        Channel channel;
        /**
         * 持久化成功后的通道。
         */
        String saved;
        /**
         * 完成的测试数量。
         */
        int results;
        /**
         * 地址格式错误数量。
         */
        int invalid;
        /**
         * 测试时使用的规范化地址。
         */
        String testedIp;
        /**
         * 真实测试结果。
         */
        boolean connected;

        /**
         * 记录当前表单通道。
         */
        @Override
        public void showChannel(Channel channel) {
            this.channel = channel;
        }

        /**
         * 记录实际保存通道。
         */
        @Override
        public void saved(String channel) {
            saved = channel;
        }

        /**
         * 记录异步连接变化。
         */
        @Override
        public void aidlStatus(boolean connected) {
            local.add(connected);
        }

        /**
         * 记录非法草稿，不允许保存。
         */
        @Override
        public void invalidAddress() {
            invalid++;
        }

        /**
         * 测试阶段不需要绘制等待框。
         */
        @Override
        public void querying(boolean scan, String ip) {
        }

        /**
         * 记录无副作用探测的真实回执。
         */
        @Override
        public void queryResult(boolean scan, String ip, boolean connected, List<String> matches) {
            results++;
            testedIp = ip;
            this.connected = connected;
        }
    }

    /**
     * 可控制连接完成时刻与设备通道支持性的应用会话替身。
     */
    private static final class Connection implements SdkConnectionPresenter.Connection {
        /**
         * 实际保存通道。
         */
        Channel channel = Channel.AIDL;
        /**
         * 设备是否只支持 WS。
         */
        boolean wsOnly;
        /**
         * 模拟异步连接完成。
         */
        boolean connected;
        /**
         * 保存的规范化端点。
         */
        String endpoint;
        /**
         * 真实连接请求次数。
         */
        int connects;
        /**
         * 本次会话固定的客户端身份。
         */
        final HuoyanSdkClient client = (HuoyanSdkClient) Proxy.newProxyInstance(
                HuoyanSdkClient.class.getClassLoader(), new Class<?>[]{HuoyanSdkClient.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("connect")) {
                        connects++;
                        return null;
                    }
                    if (method.getName().equals("isConnected")) return connected;
                    throw new AssertionError(method.getName());
                });

        /**
         * 返回经过支持性校验后的实际通道。
         */
        @Override
        public Channel channel() {
            return channel;
        }

        /**
         * 不支持 AIDL 的设备只能保存 WS。
         */
        @Override
        public void select(Channel selected) {
            channel = wsOnly ? Channel.WS : selected;
        }

        /**
         * 记录保存端点，不打开网络。
         */
        @Override
        public void endpoint(String endpoint) {
            this.endpoint = endpoint;
        }

        /**
         * 返回相同身份的会话客户端。
         */
        @Override
        public HuoyanSdkClient client() {
            return client;
        }
    }

    /**
     * 本机异步连接完成后更新页面，不停留在第一次未连接快照。
     */
    @Test
    public void aidlConnectionCompletionUpdatesStatus() {
        QueuedExecutor worker = new QueuedExecutor(), ui = new QueuedExecutor();
        Connection connection = new Connection();
        Screen screen = new Screen();
        SdkConnectionPresenter presenter = presenter(screen, connection, worker, ui, new ArrayList<>());
        presenter.showCurrent();
        presenter.connectAidl();
        assertEquals(Collections.singletonList(false), screen.local);
        connection.connected = true;
        worker.next();
        ui.next();
        assertEquals(java.util.Arrays.asList(false, true), screen.local);
        presenter.detach();
    }

    /**
     * 通道切换或离开后，排队的本机成功回执不能回写旧表单。
     */
    @Test
    public void changingChannelDiscardsQueuedAidlCompletion() {
        for (boolean leave : new boolean[]{false, true}) {
            QueuedExecutor worker = new QueuedExecutor(), ui = new QueuedExecutor();
            Connection connection = new Connection();
            Screen screen = new Screen();
            SdkConnectionPresenter presenter = presenter(screen, connection, worker, ui, new ArrayList<>());
            presenter.showCurrent();
            presenter.connectAidl();
            connection.connected = true;
            worker.next();
            if (leave) presenter.detach();
            else presenter.selectLan();
            ui.next();
            assertEquals(Collections.singletonList(false), screen.local);
            if (!leave) assertEquals(Channel.WS, screen.channel);
            presenter.detach();
        }
    }

    /**
     * WS 保存后对规范化地址发起一次无副作用测试，非法输入不覆盖保存值。
     */
    @Test
    public void wsSaveTestsNormalizedAddressAndRejectsInvalidDraft() {
        QueuedExecutor worker = new QueuedExecutor(), ui = new QueuedExecutor();
        Connection connection = new Connection();
        Screen screen = new Screen();
        List<String> probes = new ArrayList<>();
        SdkConnectionPresenter presenter = presenter(screen, connection, worker, ui, probes);
        presenter.showCurrent();
        presenter.selectLan();
        assertTrue(presenter.save(Channel.WS, " 192.168.001.002 "));
        assertEquals("ws://192.168.1.2:18086/ws", connection.endpoint);
        worker.next();
        ui.next();
        assertEquals(Collections.singletonList(connection.endpoint), probes);
        assertEquals("192.168.1.2", screen.testedIp);
        assertTrue(screen.connected);
        assertEquals("WS", screen.saved);
        assertFalse(presenter.save(Channel.WS, "invalid"));
        assertEquals(1, screen.invalid);
        assertEquals(1, screen.results);
        assertEquals("ws://192.168.1.2:18086/ws", connection.endpoint);
        presenter.detach();
    }

    /**
     * 不支持 AIDL 的真实设备通道回退，界面不能显示已保存 AIDL。
     */
    @Test
    public void unsupportedAidlDisplaysActualWsFallback() {
        QueuedExecutor worker = new QueuedExecutor(), ui = new QueuedExecutor();
        Connection connection = new Connection();
        connection.wsOnly = true;
        Screen screen = new Screen();
        SdkConnectionPresenter presenter = presenter(screen, connection, worker, ui, new ArrayList<>());
        presenter.showCurrent();
        assertTrue(presenter.save(Channel.AIDL, "invalid-unused-address"));
        assertEquals(Channel.WS, screen.channel);
        assertEquals("WS", screen.saved);
        assertTrue(screen.local.isEmpty());
        assertEquals(0, worker.pending());
        presenter.detach();
    }

    /**
     * 注入固定探测结果，测试不访问本机 SDK 或局域网服务。
     */
    private static SdkConnectionPresenter presenter(Screen screen, Connection connection,
                                                    QueuedExecutor worker, QueuedExecutor ui, List<String> probes) {
        return new SdkConnectionPresenter(screen, worker, ui, connection, new WsConnectionPresenter.Discovery() {
            /** 记录测试地址并模拟真实成功。 */
            @Override
            public boolean probe(String endpoint) {
                probes.add(endpoint);
                return true;
            }

            /** 本组用例不执行扫描。 */
            @Override
            public List<String> discover(String ip) {
                return Collections.emptyList();
            }
        });
    }
}
