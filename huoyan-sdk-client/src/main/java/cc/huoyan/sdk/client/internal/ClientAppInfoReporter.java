package cc.huoyan.sdk.client.internal;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import cc.huoyan.app.aidl.BaseResultParcel;
import cc.huoyan.sdk.client.SdkLog;

/** 在持久 SDK 连接上定期发送宿主应用资料。 */
final class ClientAppInfoReporter {
    static final int UNSUPPORTED = 40002;
    private static final long CONNECT_RECHECK_SECONDS = 5;
    private static final long REPORT_INTERVAL_SECONDS = 180;
    private static final String TAG = "ClientAppInfoReporter";

    private final Context context;
    private final SdkChannelBridge transport;
    private final SdkLog log;
    private ScheduledExecutorService worker;
    private boolean observedConnected;
    private boolean unsupportedOnConnection;

    ClientAppInfoReporter(Context context, SdkChannelBridge transport, SdkLog log) {
        this.context = context;
        this.transport = transport;
        this.log = log;
    }

    synchronized void start() {
        if (worker != null) return;
        worker = Executors.newSingleThreadScheduledExecutor(command -> {
            Thread thread = new Thread(command, "sdk-client-app-info");
            thread.setDaemon(true);
            return thread;
        });
        worker.execute(this::reportAndSchedule);
    }

    synchronized void close() {
        if (worker == null) return;
        worker.shutdownNow();
        worker = null;
        observedConnected = false;
        unsupportedOnConnection = false;
    }

    private void reportAndSchedule() {
        long delaySeconds = REPORT_INTERVAL_SECONDS;
        try {
            if (!transport.isConnected()) {
                observedConnected = false;
                unsupportedOnConnection = false;
                delaySeconds = CONNECT_RECHECK_SECONDS;
                return;
            }
            if (!observedConnected) {
                observedConnected = true;
                unsupportedOnConnection = false;
            }
            if (unsupportedOnConnection) {
                delaySeconds = CONNECT_RECHECK_SECONDS;
                return;
            }

            BaseResultParcel result = report();
            if (result == null) {
                log.log(TAG, "应用资料上报未收到回执");
            } else if (result.getCode() == UNSUPPORTED) {
                unsupportedOnConnection = true;
                delaySeconds = CONNECT_RECHECK_SECONDS;
            } else if (result.getCode() != 0) {
                log.log(TAG, "应用资料上报失败，错误码 " + result.getCode());
            }
        } catch (PackageManager.NameNotFoundException | RuntimeException failure) {
            log.log(TAG, "应用资料上报未完成：" + failure.getClass().getSimpleName());
        } finally {
            synchronized (this) {
                if (worker != null) worker.schedule(this::reportAndSchedule,
                        delaySeconds, TimeUnit.SECONDS);
            }
        }
    }

    private BaseResultParcel report() throws PackageManager.NameNotFoundException {
        String appPackage = context.getPackageName();
        PackageManager manager = context.getPackageManager();
        PackageInfo info = manager.getPackageInfo(appPackage, 0);
        if (info.versionName == null || info.versionName.trim().isEmpty()) return null;
        CharSequence label = manager.getApplicationLabel(context.getApplicationInfo());
        String appName = label == null ? "" : label.toString().trim();
        if (appName.isEmpty()) appName = appPackage;
        return transport.reportClientAppInfo(appPackage, appName, info.versionName, serial());
    }

    @SuppressLint({"HardwareIds", "MissingPermission"})
    private static String serial() {
        try {
            String value = Build.VERSION.SDK_INT >= 26 ? Build.getSerial() : Build.SERIAL;
            return value == null || value.trim().isEmpty() || Build.UNKNOWN.equalsIgnoreCase(value.trim())
                    ? null : value.trim();
        } catch (SecurityException unavailable) {
            return null;
        }
    }
}
