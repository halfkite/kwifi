package com.halfkite.kwifi.core;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.IBinder;
import com.halfkite.kwifi.BuildConfig;
import com.halfkite.kwifi.IShellService;
import com.halfkite.kwifi.core.Models.PrivilegeMode;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import rikka.shizuku.Shizuku;

public final class PrivilegeExecutor {
    public interface Listener {
        void onPrivilegeChanged(PrivilegeMode mode);
    }

    public static final class ExecResult {
        public final int code;
        public final String out;

        public ExecResult(int code, String out) {
            this.code = code;
            this.out = out == null ? "" : out;
        }

        public boolean ok() {
            return code == 0;
        }
    }

    private static final int SHIZUKU_REQ_CODE = 1101;

    private final Context appContext;
    private final Object rootLock = new Object();
    private final AtomicInteger cmdSeq = new AtomicInteger(1);

    private volatile boolean rootAvailable = false;
    private volatile boolean shizukuBinderReady = false;
    private volatile boolean shizukuGranted = false;
    private volatile IShellService shizukuService = null;
    private volatile Listener listener;

    private Process suProcess;
    private BufferedWriter suIn;
    private BufferedReader suOut;

    private final Shizuku.UserServiceArgs userServiceArgs;

    private final ServiceConnection shizukuConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            shizukuService = IShellService.Stub.asInterface(service);
            notifyChanged();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            shizukuService = null;
            notifyChanged();
        }
    };

    private final Shizuku.OnBinderReceivedListener binderReceivedListener = () -> {
        shizukuBinderReady = true;
        refreshShizukuPermission();
    };

    private final Shizuku.OnBinderDeadListener binderDeadListener = () -> {
        shizukuBinderReady = false;
        shizukuGranted = false;
        shizukuService = null;
        notifyChanged();
    };

    private final Shizuku.OnRequestPermissionResultListener permListener = (requestCode, grantResult) -> {
        if (requestCode == SHIZUKU_REQ_CODE) {
            shizukuGranted = (grantResult == PackageManager.PERMISSION_GRANTED);
            if (shizukuGranted) {
                bindShizukuService();
            }
            notifyChanged();
        }
    };

    public PrivilegeExecutor(Context context) {
        this.appContext = context.getApplicationContext();
        this.userServiceArgs = new Shizuku.UserServiceArgs(
                new ComponentName(appContext, ShizukuShellService.class))
                .daemon(false)
                .processNameSuffix("shizuku_shell")
                .debuggable(BuildConfig.DEBUG)
                .version(BuildConfig.VERSION_CODE);

        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener);
            Shizuku.addBinderDeadListener(binderDeadListener);
            Shizuku.addRequestPermissionResultListener(permListener);
        } catch (Throwable ignored) {}
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public void probeAll() {
        probeRoot();
        refreshShizukuPermission();
        notifyChanged();
    }

    public boolean probeRoot() {
        synchronized (rootLock) {
            ExecResult r = execViaSuInternal("id -u", 3000);
            rootAvailable = r.ok() && r.out.trim().startsWith("0");
            if (!rootAvailable) {
                closeSuLocked();
            }
            return rootAvailable;
        }
    }

    public void refreshShizukuPermission() {
        try {
            shizukuBinderReady = Shizuku.pingBinder();
            if (!shizukuBinderReady) {
                shizukuGranted = false;
                shizukuService = null;
                return;
            }
            shizukuGranted = (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED);
            if (shizukuGranted && shizukuService == null) {
                bindShizukuService();
            }
        } catch (Throwable t) {
            shizukuBinderReady = false;
            shizukuGranted = false;
        }
    }

    public boolean requestShizukuPermission() {
        try {
            if (!Shizuku.pingBinder()) return false;
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                shizukuGranted = true;
                bindShizukuService();
                notifyChanged();
                return true;
            }
            if (Shizuku.shouldShowRequestPermissionRationale()) {
                return false;
            }
            Shizuku.requestPermission(SHIZUKU_REQ_CODE);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void bindShizukuService() {
        try {
            if (shizukuService != null) return;
            Shizuku.bindUserService(userServiceArgs, shizukuConn);
        } catch (Throwable ignored) {}
    }

    public PrivilegeMode getMode() {
        if (rootAvailable) return PrivilegeMode.ROOT;
        if (shizukuBinderReady && shizukuGranted) return PrivilegeMode.SHIZUKU;
        return PrivilegeMode.NONE;
    }

    public boolean isShizukuAvailable() {
        return shizukuBinderReady;
    }

    public boolean isShizukuGranted() {
        return shizukuGranted;
    }

    public boolean canControlHotspot() {
        PrivilegeMode m = getMode();
        return m == PrivilegeMode.ROOT || m == PrivilegeMode.SHIZUKU;
    }

    public boolean canReadArpFull() {
        PrivilegeMode m = getMode();
        return m == PrivilegeMode.ROOT || m == PrivilegeMode.SHIZUKU;
    }

    public boolean canShapeAndBlock() {
        return getMode() == PrivilegeMode.ROOT;
    }

    public boolean canStealthRewrite() {
        return getMode() == PrivilegeMode.ROOT;
    }

    public ExecResult execPrivileged(String cmd, int timeoutMs) {
        if (rootAvailable) {
            synchronized (rootLock) {
                ExecResult r = execViaSuInternal(cmd, timeoutMs);
                if (r.code != -99) return r;
            }
        }
        IShellService svc = shizukuService;
        if (shizukuBinderReady && shizukuGranted && svc != null) {
            try {
                String raw = svc.exec(cmd, timeoutMs);
                return parseServiceOutput(raw);
            } catch (Throwable t) {
                shizukuService = null;
                bindShizukuService();
            }
        }
        return execLocal(cmd, timeoutMs);
    }

    public ExecResult execRootOnly(String cmd, int timeoutMs) {
        if (!rootAvailable) {
            return new ExecResult(-1, "root_required");
        }
        synchronized (rootLock) {
            return execViaSuInternal(cmd, timeoutMs);
        }
    }

    public ExecResult execLocal(String cmd, int timeoutMs) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c", cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            StringBuilder sb = new StringBuilder(256);
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
            Thread reader = new Thread(() -> {
                try {
                    char[] buf = new char[512];
                    int n;
                    while ((n = br.read(buf)) != -1) {
                        if (sb.length() < 65536) sb.append(buf, 0, n);
                    }
                } catch (Exception ignored) {}
            }, "kwifi-local-read");
            reader.start();
            boolean done = p.waitFor(Math.max(500L, timeoutMs), TimeUnit.MILLISECONDS);
            if (!done) {
                p.destroyForcibly();
                reader.join(200);
                return new ExecResult(124, sb.toString());
            }
            reader.join(300);
            return new ExecResult(p.exitValue(), sb.toString());
        } catch (Exception e) {
            return new ExecResult(-1, e.getMessage());
        } finally {
            if (p != null) {
                try { p.destroy(); } catch (Exception ignored) {}
            }
        }
    }

    private ExecResult execViaSuInternal(String cmd, int timeoutMs) {
        if (!ensureSuLocked()) {
            return new ExecResult(-99, "su_unavailable");
        }
        int seq = cmdSeq.getAndIncrement();
        String sentinel = "__KWIFI_DONE_" + seq + "_";
        try {
            suIn.write(cmd);
            suIn.write("\necho " + sentinel + "$?__\n");
            suIn.flush();

            StringBuilder out = new StringBuilder(512);
            long deadline = System.currentTimeMillis() + Math.max(800L, timeoutMs);
            while (System.currentTimeMillis() < deadline) {
                while (!suOut.ready()) {
                    if (!isProcessAlive(suProcess)) {
                        closeSuLocked();
                        return new ExecResult(-99, "su_exited");
                    }
                    if (System.currentTimeMillis() >= deadline) {
                        closeSuLocked();
                        return new ExecResult(124, out.toString());
                    }
                    Thread.sleep(12);
                }
                String line = suOut.readLine();
                if (line == null) {
                    closeSuLocked();
                    return new ExecResult(-99, "su_eof");
                }
                int idx = line.indexOf(sentinel);
                if (idx >= 0) {
                    if (idx > 0) {
                        out.append(line, 0, idx).append('\n');
                    }
                    String rest = line.substring(idx + sentinel.length());
                    int end = rest.indexOf("__");
                    int exitCode = 0;
                    if (end > 0) {
                        try {
                            exitCode = Integer.parseInt(rest.substring(0, end).trim());
                        } catch (NumberFormatException ignored) {}
                    }
                    return new ExecResult(exitCode, out.toString());
                }
                if (out.length() < 131072) {
                    out.append(line).append('\n');
                }
            }
            closeSuLocked();
            return new ExecResult(124, out.toString());
        } catch (Exception e) {
            closeSuLocked();
            return new ExecResult(-99, e.getMessage());
        }
    }

    private boolean ensureSuLocked() {
        if (suProcess != null && isProcessAlive(suProcess)) return true;
        closeSuLocked();
        try {
            ProcessBuilder pb = new ProcessBuilder("su");
            pb.redirectErrorStream(true);
            suProcess = pb.start();
            suIn = new BufferedWriter(new OutputStreamWriter(suProcess.getOutputStream(), StandardCharsets.UTF_8));
            suOut = new BufferedReader(new InputStreamReader(suProcess.getInputStream(), StandardCharsets.UTF_8));
            return true;
        } catch (Exception e) {
            closeSuLocked();
            return false;
        }
    }

    private void closeSuLocked() {
        try { if (suIn != null) suIn.close(); } catch (Exception ignored) {}
        try { if (suOut != null) suOut.close(); } catch (Exception ignored) {}
        try { if (suProcess != null) suProcess.destroyForcibly(); } catch (Exception ignored) {}
        suIn = null;
        suOut = null;
        suProcess = null;
    }

    private static boolean isProcessAlive(Process p) {
        if (p == null) return false;
        try {
            p.exitValue();
            return false;
        } catch (IllegalThreadStateException e) {
            return true;
        }
    }

    private static ExecResult parseServiceOutput(String raw) {
        if (raw == null || raw.isEmpty()) return new ExecResult(-1, "");
        int nl = raw.indexOf('\n');
        if (nl < 0) {
            try { return new ExecResult(Integer.parseInt(raw.trim()), ""); }
            catch (NumberFormatException e) { return new ExecResult(0, raw); }
        }
        int code = 0;
        try { code = Integer.parseInt(raw.substring(0, nl).trim()); }
        catch (NumberFormatException ignored) {}
        return new ExecResult(code, raw.substring(nl + 1));
    }

    private void notifyChanged() {
        Listener l = this.listener;
        if (l != null) {
            l.onPrivilegeChanged(getMode());
        }
    }

    public void shutdown() {
        synchronized (rootLock) {
            closeSuLocked();
        }
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener);
            Shizuku.removeBinderDeadListener(binderDeadListener);
            Shizuku.removeRequestPermissionResultListener(permListener);
            if (shizukuService != null) {
                Shizuku.unbindUserService(userServiceArgs, shizukuConn, true);
            }
        } catch (Throwable ignored) {}
        shizukuService = null;
    }
}
