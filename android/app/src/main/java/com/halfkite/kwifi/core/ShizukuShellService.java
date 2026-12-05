package com.halfkite.kwifi.core;

import android.content.Context;
import android.os.Process;
import com.halfkite.kwifi.IShellService;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

public class ShizukuShellService extends IShellService.Stub {
    public ShizukuShellService() {
    }

    public ShizukuShellService(Context context) {
    }

    @Override
    public void destroy() {
        System.exit(0);
    }

    @Override
    public int getUid() {
        return Process.myUid();
    }

    @Override
    public String exec(String cmd, int timeoutMs) {
        if (cmd == null || cmd.trim().isEmpty()) {
            return "0\n";
        }
        long timeout = Math.max(500L, timeoutMs);
        java.lang.Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c", cmd);
            pb.redirectErrorStream(true);
            proc = pb.start();
            StringBuilder out = new StringBuilder(512);
            BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
            Thread reader = new Thread(() -> {
                try {
                    char[] buf = new char[1024];
                    int n;
                    while ((n = br.read(buf)) != -1) {
                        if (out.length() < 131072) {
                            out.append(buf, 0, n);
                        }
                    }
                } catch (Exception ignored) {}
            }, "kwifi-shizuku-read");
            reader.start();

            boolean finished = proc.waitFor(timeout, TimeUnit.MILLISECONDS);
            if (!finished) {
                proc.destroyForcibly();
                reader.join(300);
                return "124\ntimeout\n" + out;
            }
            reader.join(500);
            int code = proc.exitValue();
            return code + "\n" + out;
        } catch (Exception e) {
            return "1\n" + e.getMessage();
        } finally {
            if (proc != null) {
                try { proc.destroy(); } catch (Exception ignored) {}
            }
        }
    }
}
