package cc.huoyan.retail.settings;

import cc.huoyan.retail.testing.QueuedExecutor;
import cc.huoyan.sdk.client.model.Capability;
import cc.huoyan.sdk.client.model.CertInfo;
import cc.huoyan.sdk.client.model.StatusSnapshot;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * 授权面板只读任务的部分结果、刷新代次及等待状态回归。
 */
public class PanelPresenterTest {
    /**
     * 不依赖 Android 的展示出口。
     */
    private static final class Screen implements PanelPresenter.View {
        /**
         * 当前是否等待。
         */
        boolean loading;
        /**
         * 已交付快照数量。
         */
        int completions;
        /**
         * 独立能力版本回执。
         */
        Capability capability;

        /**
         * 记录等待状态。
         */
        @Override
        public void panelLoading(boolean busy) {
            loading = busy;
        }

        /**
         * 即使没有证书也保留能力版本。
         */
        @Override
        public void panelLoaded(StatusSnapshot status, CertInfo cert, Capability capability) {
            completions++;
            this.capability = capability;
        }
    }

    /**
     * 证书不可用时仍交付独立版本；销毁后不能回写旧页面。
     */
    @Test
    public void panelForwardsCapabilityWithoutCertificate() {
        QueuedExecutor worker = new QueuedExecutor(), ui = new QueuedExecutor();
        Screen view = new Screen();
        Capability capability = new Capability(0, null, 2, false, false, false,
                false, false, false, "2.0.0", 7);
        PanelPresenter presenter = new PanelPresenter(view, worker, ui,
                () -> new PanelPresenter.PanelResult(null, null, capability));
        presenter.refresh();
        assertTrue(view.loading);
        worker.next();
        ui.next();
        assertFalse(view.loading);
        assertSame(capability, view.capability);
        presenter.refresh();
        worker.next();
        presenter.detach();
        ui.next();
        assertEquals(1, view.completions);
    }

    /**
     * 查询异常也结束等待并交付未知快照，页面可再次刷新。
     */
    @Test
    public void failureEndsLoadingAndAllowsRetry() {
        QueuedExecutor worker = new QueuedExecutor(), ui = new QueuedExecutor();
        Screen view = new Screen();
        int[] calls = {0};
        PanelPresenter presenter = new PanelPresenter(view, worker, ui, () -> {
            if (calls[0]++ == 0) throw new IllegalStateException("offline");
            return new PanelPresenter.PanelResult(null, null, null);
        });
        presenter.refresh();
        worker.next();
        ui.next();
        assertFalse(view.loading);
        assertEquals(1, view.completions);
        presenter.refresh();
        worker.next();
        ui.next();
        assertEquals(2, view.completions);
    }

    /**
     * 后发刷新作废前次回执，旧任务不能提前关闭当前等待。
     */
    @Test
    public void staleReadCannotFinishNewerRefresh() {
        QueuedExecutor worker = new QueuedExecutor(), ui = new QueuedExecutor();
        Screen view = new Screen();
        PanelPresenter presenter = new PanelPresenter(view, worker, ui,
                () -> new PanelPresenter.PanelResult(null, null, null));
        presenter.refresh();
        worker.next();
        presenter.refresh();
        ui.next();
        assertTrue(view.loading);
        assertEquals(0, view.completions);
        worker.next();
        ui.next();
        assertFalse(view.loading);
        assertEquals(1, view.completions);
    }
}
