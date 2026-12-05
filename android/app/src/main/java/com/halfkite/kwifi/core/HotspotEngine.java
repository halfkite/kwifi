package com.halfkite.kwifi.core;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Debug;
import com.halfkite.kwifi.BuildConfig;
import com.halfkite.kwifi.core.Models.ActionResult;
import com.halfkite.kwifi.core.Models.DeviceInfo;
import com.halfkite.kwifi.core.Models.DeviceRule;
import com.halfkite.kwifi.core.Models.HotspotConfig;
import com.halfkite.kwifi.core.Models.PrivilegeMode;
import com.halfkite.kwifi.core.Models.StatusSnapshot;
import com.halfkite.kwifi.core.Models.StealthConfig;
import com.halfkite.kwifi.core.Models.TrafficSample;
import com.halfkite.kwifi.core.PrivilegeExecutor.ExecResult;
import java.io.BufferedReader;
import java.io.FileReader;
import java.lang.reflect.Method;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public final class HotspotEngine {
    public interface Listener {
        void onSnapshot(StatusSnapshot snapshot);
    }

    public static final int HISTORY_CAP = 48;
    private static final int LOG_CAP = 60;

    private final Context appContext;
    private final ConfigStore store;
    private final PrivilegeExecutor priv;
    private final ScheduledExecutorService executor;

    private final Object stateLock = new Object();
    private final ArrayDeque<TrafficSample> history = new ArrayDeque<>(HISTORY_CAP);
    private final ArrayDeque<String> logs = new ArrayDeque<>(LOG_CAP);
    private final Map<String, DeviceRule> rules = new LinkedHashMap<>();
    private final Map<String, long[]> lastDevBytes = new HashMap<>(); // ip -> [downBytes, upBytes, ts]
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private ScheduledFuture<?> pollTask;
    private volatile StatusSnapshot latestSnapshot = new StatusSnapshot();
    private volatile boolean guardRunning = false;
    private volatile boolean rulesDirty = true;
    private volatile String detectedShapingBackend = "未启用";
    private volatile Boolean tcHtbSupported = null;

    private long prevApRxBytes = -1;
    private long prevApTxBytes = -1;
    private long prevSampleMs = 0;

    public HotspotEngine(Context context, ConfigStore store, PrivilegeExecutor priv) {
        this.appContext = context.getApplicationContext();
        this.store = store;
        this.priv = priv;
        this.executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "kwifi-engine");
            t.setDaemon(true);
            return t;
        });
        synchronized (stateLock) {
            this.rules.putAll(store.getDeviceRules());
        }
        this.priv.setListener(mode -> {
            addLog("权限模式切换为: " + mode.label);
            rulesDirty = true;
            requestRefresh();
        });
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
            listener.onSnapshot(latestSnapshot);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public void setGuardRunning(boolean running) {
        this.guardRunning = running;
        requestRefresh();
    }

    public void start() {
        executor.execute(() -> {
            priv.probeAll();
            pollOnce();
        });
        resumePolling();
    }

    public void resumePolling() {
        synchronized (stateLock) {
            if (pollTask != null && !pollTask.isCancelled()) return;
            pollTask = executor.scheduleWithFixedDelay(this::safePoll, 0, 2000, TimeUnit.MILLISECONDS);
        }
    }

    public void pausePolling() {
        if (guardRunning) return;
        synchronized (stateLock) {
            if (pollTask != null) {
                pollTask.cancel(false);
                pollTask = null;
            }
        }
    }

    public void requestRefresh() {
        executor.execute(this::safePoll);
    }

    public void reprobePrivileges() {
        executor.execute(() -> {
            priv.probeAll();
            rulesDirty = true;
            safePoll();
        });
    }

    public StatusSnapshot getLatestSnapshot() {
        return latestSnapshot;
    }

    public HotspotConfig getHotspotConfig() {
        return store.getHotspotConfig();
    }

    public StealthConfig getStealthConfig() {
        return store.getStealthConfig();
    }

    public ActionResult updateOfflineHotspot(boolean enabled) {
        HotspotConfig cfg = store.getHotspotConfig();
        cfg.offlineHotspot = enabled;
        store.saveHotspotConfig(cfg);
        addLog("未联网开热点已" + (enabled ? "开启" : "关闭"));
        requestRefresh();
        return ActionResult.success(enabled ? "已开启：未联网也能开启热点" : "已关闭：仅在联网时开启热点");
    }

    public ActionResult toggleHotspot(boolean wantOn) {
        if (!priv.canControlHotspot()) {
            return ActionResult.fail("需要 Root 或 Shizuku 权限才可直接开关热点；请点「系统热点」手动开启。");
        }
        if (wantOn) {
            HotspotConfig cfg = store.getHotspotConfig();
            boolean noUplink = latestSnapshot.uplinkIface == null || latestSnapshot.uplinkIface.isEmpty();
            if (noUplink && !cfg.offlineHotspot) {
                return ActionResult.fail("当前未联网，已关闭「未联网也能开启热点」；请在设置中开启该功能。");
            }

            String bandArg = "5".equals(cfg.band) ? "5" : "2.4";
            String softApCmd = cfg.password != null && cfg.password.length() >= 8
                    ? ("cmd wifi start-softap " + shellQuote(cfg.ssid) + " wpa2 "
                            + shellQuote(cfg.password) + " -b " + bandArg)
                    : ("cmd wifi start-softap " + shellQuote(cfg.ssid) + " open -b " + bandArg);

            ExecResult r;
            if (noUplink) {
                r = priv.execPrivileged(softApCmd, 6000);
                if (!r.ok()) {
                    r = priv.execPrivileged("cmd connectivity start-tethering wifi", 6000);
                }
            } else {
                r = priv.execPrivileged("cmd connectivity start-tethering wifi", 6000);
                if (!r.ok()) {
                    r = priv.execPrivileged(softApCmd, 6000);
                }
            }
            if (!r.ok()) {
                addLog("开启热点失败: " + r.out.trim());
                return ActionResult.fail("开启热点失败: " + trimOneLine(r.out, "系统拒绝操作"));
            }
            addLog(noUplink ? "已发送离线热点开启指令" : "已发送开启热点指令");
            rulesDirty = true;
            requestRefresh();
            return ActionResult.success(noUplink ? "离线热点已开启（未联网本地模式）" : "热点已开启");
        } else {
            ExecResult r = priv.execPrivileged("cmd connectivity stop-tethering wifi", 5000);
            if (!r.ok()) {
                r = priv.execPrivileged("cmd wifi stop-softap", 5000);
            }
            if (!r.ok()) {
                addLog("关闭热点失败: " + r.out.trim());
                return ActionResult.fail("关闭热点失败: " + trimOneLine(r.out, "系统拒绝操作"));
            }
            addLog("热点已关闭");
            requestRefresh();
            return ActionResult.success("热点已关闭");
        }
    }

    public ActionResult restartHotspot() {
        if (!priv.canControlHotspot()) {
            return ActionResult.fail("需要 Root 或 Shizuku 权限才可重启热点。");
        }
        ActionResult stopRes = toggleHotspot(false);
        if (!stopRes.ok) return stopRes;
        try { Thread.sleep(600); } catch (InterruptedException ignored) {}
        return toggleHotspot(true);
    }

    public ActionResult updateHotspotConfig(String ssid, String password, String band) {
        HotspotConfig cfg = store.getHotspotConfig();
        cfg.ssid = ssid == null || ssid.trim().isEmpty() ? "kwifi" : ssid.trim();
        cfg.password = password == null ? "" : password;
        cfg.band = (band == null || band.isEmpty()) ? "auto" : band;
        store.saveHotspotConfig(cfg);
        addLog("已更新热点配置: " + cfg.ssid);

        if (priv.canControlHotspot()) {
            String bandArg = "5".equals(cfg.band) ? "5" : "2.4";
            if (cfg.password.length() >= 8) {
                priv.execPrivileged("cmd wifi set-softap " + shellQuote(cfg.ssid)
                        + " wpa2 " + shellQuote(cfg.password) + " -b " + bandArg, 4000);
            }
            if (latestSnapshot.active) {
                return restartHotspot();
            }
        }
        requestRefresh();
        return ActionResult.success("热点配置已保存");
    }

    public ActionResult updateBandwidthPolicy(double totalMbps, int hostPrio) {
        HotspotConfig cfg = store.getHotspotConfig();
        cfg.totalMbps = Math.max(0, totalMbps);
        cfg.hostPrio = Math.max(1, Math.min(5, hostPrio));
        store.saveHotspotConfig(cfg);
        rulesDirty = true;
        addLog("带宽策略已更新: 总上限 " + (cfg.totalMbps <= 0 ? "自动" : cfg.totalMbps + " Mbps") + " · 本机 P" + cfg.hostPrio);
        requestRefresh();
        return ActionResult.success("带宽策略已更新");
    }

    public ActionResult updateStealth(StealthConfig stealth) {
        store.saveStealthConfig(stealth);
        rulesDirty = true;
        addLog("隐身配置已更新: IPv6=" + stealth.blockIpv6
                + " 组播=" + stealth.blockMulticast
                + " TTL=" + (stealth.ttlMode == 0 ? "关闭" : stealth.ttlMode));
        if (!priv.canStealthRewrite() && (stealth.blockIpv6 || stealth.blockMulticast || stealth.ttlMode != 0)) {
            requestRefresh();
            return ActionResult.fail("已保存配置；数据面隐身改写需要 Root 权限。");
        }
        requestRefresh();
        return ActionResult.success("隐身模式已更新");
    }

    public ActionResult updateDeviceRule(DeviceRule rule) {
        if (rule == null || rule.mac == null || rule.mac.trim().isEmpty()) {
            return ActionResult.fail("无效 MAC 地址");
        }
        String mac = ConfigStore.normalizeMac(rule.mac);
        synchronized (stateLock) {
            DeviceRule existing = rules.get(mac);
            if (existing == null) existing = new DeviceRule();
            existing.mac = mac;
            existing.alias = rule.alias == null ? "" : rule.alias.trim();
            existing.note = rule.note == null ? "" : rule.note.trim();
            existing.downMbps = Math.max(0, rule.downMbps);
            existing.upMbps = Math.max(0, rule.upMbps);
            existing.prio = Math.max(1, Math.min(5, rule.prio));
            existing.blocked = rule.blocked;
            rules.put(mac, existing);
            store.saveDeviceRules(rules);
        }
        rulesDirty = true;
        addLog("已更新设备规则: " + mac + (rule.blocked ? " [封禁]" : ""));
        if (!priv.canShapeAndBlock() && (rule.blocked || rule.downMbps > 0 || rule.upMbps > 0)) {
            requestRefresh();
            return ActionResult.fail("备注已保存；封禁与限速执行需要 Root 权限。");
        }
        requestRefresh();
        return ActionResult.success("设备规则已保存");
    }

    public ActionResult deleteDeviceRecord(String mac) {
        String key = ConfigStore.normalizeMac(mac);
        if (key.isEmpty()) return ActionResult.fail("无效 MAC");
        synchronized (stateLock) {
            rules.remove(key);
            store.saveDeviceRules(rules);
        }
        rulesDirty = true;
        addLog("已移除设备记录: " + key);
        requestRefresh();
        return ActionResult.success("已删除设备记录");
    }

    public String runDoctor() {
        StringBuilder sb = new StringBuilder();
        sb.append("kwifi Android ").append(BuildConfig.VERSION_NAME).append('\n');
        sb.append("设备型号: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" (Android ").append(Build.VERSION.RELEASE).append(" / SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("权限模式: ").append(priv.getMode().label)
                .append(" (Shizuku 服务=").append(priv.isShizukuAvailable() ? "在线" : "未运行")
                .append(", 授权=").append(priv.isShizukuGranted() ? "已授" : "未授").append(")\n");
        StatusSnapshot s = latestSnapshot;
        sb.append("热点状态: ").append(s.active ? "开启" : "关闭")
                .append(" | AP网卡=").append(s.apIface.isEmpty() ? "未检测到" : s.apIface)
                .append(" | 上行=").append(s.uplinkIface.isEmpty() ? "—" : s.uplinkIface).append('\n');
        sb.append("数据面引擎: ").append(detectedShapingBackend).append('\n');

        Debug.MemoryInfo mi = new Debug.MemoryInfo();
        Debug.getMemoryInfo(mi);
        long javaHeapKb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1024;
        sb.append(String.format(Locale.ROOT, "内存占用: Total PSS=%.1f MB (%d KB) | Java Heap=%.1f MB\n",
                mi.getTotalPss() / 1024.0, mi.getTotalPss(), javaHeapKb / 1024.0));

        if (priv.canReadArpFull()) {
            ExecResult tools = priv.execPrivileged(
                    "for c in su ip iptables ip6tables tc; do which $c 2>/dev/null || echo \"missing:$c\"; done", 2500);
            sb.append("工具链检测:\n").append(tools.out.trim()).append('\n');
        } else {
            sb.append("工具链检测: 无 Root/Shizuku，跳过系统命令探测\n");
        }
        return sb.toString();
    }

    private void safePoll() {
        try {
            pollOnce();
        } catch (Throwable t) {
            addLog("采样异常: " + t.getMessage());
        }
    }

    private void pollOnce() {
        long now = System.currentTimeMillis();
        PrivilegeMode mode = priv.getMode();
        HotspotConfig cfg = store.getHotspotConfig();
        StealthConfig stealth = store.getStealthConfig();

        IfaceState ifaceState = detectInterfaces(mode);
        boolean active = ifaceState.apActive;

        // Read /proc/net/dev
        String procNetDev = readFileOrCmd("/proc/net/dev", mode);
        Map<String, long[]> devStats = parseProcNetDev(procNetDev);
        long inBps = 0;
        long outBps = 0;
        if (active && !ifaceState.apIface.isEmpty()) {
            long[] rxtx = devStats.get(ifaceState.apIface);
            if (rxtx != null) {
                long rx = rxtx[0]; // from clients into phone (client upload)
                long tx = rxtx[1]; // from phone out to clients (client download)
                if (prevSampleMs > 0 && now > prevSampleMs && prevApRxBytes >= 0 && prevApTxBytes >= 0) {
                    long dtMs = Math.max(200, now - prevSampleMs);
                    if (tx >= prevApTxBytes) inBps = (tx - prevApTxBytes) * 1000L / dtMs;
                    if (rx >= prevApRxBytes) outBps = (rx - prevApRxBytes) * 1000L / dtMs;
                }
                prevApRxBytes = rx;
                prevApTxBytes = tx;
                prevSampleMs = now;
            }
        } else {
            prevApRxBytes = -1;
            prevApTxBytes = -1;
            prevSampleMs = now;
        }

        // Discover clients
        Map<String, NeighborEntry> discovered = discoverNeighbors(mode, ifaceState.apIface);

        // Apply/sync iptables/tc rules if dirty and Root is available
        if (mode == PrivilegeMode.ROOT && (rulesDirty || active)) {
            if (rulesDirty) {
                syncKernelRules(ifaceState.apIface, ifaceState.uplinkIface, cfg, stealth, discovered);
                rulesDirty = false;
            }
        } else if (mode != PrivilegeMode.ROOT) {
            detectedShapingBackend = "未启用（需 Root）";
        }

        // Read per-client counters if Root
        Map<String, long[]> acctCounters = Collections.emptyMap();
        Map<String, Long> blockDrops = Collections.emptyMap();
        if (mode == PrivilegeMode.ROOT && active) {
            ExecResult acctRes = priv.execRootOnly("iptables -L KWIFI_ACCT -vxn 2>/dev/null", 2500);
            if (acctRes.ok()) {
                acctCounters = parseIptablesCounters(acctRes.out);
            }
            ExecResult blkRes = priv.execRootOnly("iptables -L KWIFI_BLOCK -vxn 2>/dev/null", 2500);
            if (blkRes.ok()) {
                blockDrops = parseBlockDrops(blkRes.out);
            }
        }

        List<DeviceInfo> clients = buildClientList(now, discovered, acctCounters, blockDrops);

        Debug.MemoryInfo mi = new Debug.MemoryInfo();
        Debug.getMemoryInfo(mi);

        StatusSnapshot snap = new StatusSnapshot();
        snap.ts = now;
        snap.active = active;
        snap.apIface = ifaceState.apIface;
        snap.uplinkIface = ifaceState.uplinkIface;
        snap.uplinkIp = ifaceState.uplinkIp;
        snap.uplinkSpeedMbps = 0;
        snap.ssid = !ifaceState.detectedSsid.isEmpty() ? ifaceState.detectedSsid : cfg.ssid;
        snap.band = cfg.band;
        snap.inBps = inBps;
        snap.outBps = outBps;
        snap.privilegeMode = mode;
        snap.shizukuAvailable = priv.isShizukuAvailable();
        snap.shizukuGranted = priv.isShizukuGranted();
        snap.shapingBackend = detectedShapingBackend;
        snap.dataplaneActive = (mode == PrivilegeMode.ROOT) && active;
        snap.pssKb = mi.getTotalPss();
        snap.guardRunning = guardRunning;
        snap.clients = clients;

        synchronized (stateLock) {
            if (history.size() >= HISTORY_CAP) history.removeFirst();
            history.addLast(new TrafficSample(inBps, outBps));
            snap.history = new ArrayList<>(history);
            snap.logs = new ArrayList<>(logs);
            store.saveDeviceRules(rules);
        }

        latestSnapshot = snap;
        for (Listener l : listeners) {
            l.onSnapshot(snap);
        }
    }

    private List<DeviceInfo> buildClientList(
            long now,
            Map<String, NeighborEntry> discovered,
            Map<String, long[]> acctCounters,
            Map<String, Long> blockDrops) {
        List<DeviceInfo> out = new ArrayList<>();
        synchronized (stateLock) {
            for (Map.Entry<String, NeighborEntry> e : discovered.entrySet()) {
                String mac = e.getKey();
                NeighborEntry ne = e.getValue();
                DeviceRule rule = rules.get(mac);
                if (rule == null) {
                    rule = new DeviceRule();
                    rule.mac = mac;
                    rules.put(mac, rule);
                }
                rule.lastSeen = now;
                if (!ne.ip.isEmpty()) rule.lastIp = ne.ip;
                if (!ne.hostname.isEmpty()) rule.lastHostname = ne.hostname;
            }

            for (DeviceRule rule : rules.values()) {
                NeighborEntry onlineEntry = discovered.get(rule.mac);
                boolean online = (onlineEntry != null);
                String ip = online ? onlineEntry.ip : rule.lastIp;
                String host = online && !onlineEntry.hostname.isEmpty()
                        ? onlineEntry.hostname : rule.lastHostname;

                DeviceIdentifier.Identification id = DeviceIdentifier.identify(rule.mac, host, rule.alias);
                DeviceInfo info = new DeviceInfo();
                info.mac = rule.mac;
                info.ip = ip;
                info.hostname = host;
                info.displayName = id.displayName;
                info.kind = id.kind;
                info.model = id.model;
                info.icon = id.icon;
                info.randomMac = id.randomMac;
                info.online = online;
                info.blocked = rule.blocked;
                info.lastSeen = rule.lastSeen;
                info.rule = rule;

                if (online && !ip.isEmpty()) {
                    long[] bytes = acctCounters.get(ip);
                    if (bytes != null) {
                        long[] prev = lastDevBytes.get(ip);
                        if (prev != null && now > prev[2]) {
                            long dt = Math.max(200, now - prev[2]);
                            if (bytes[0] >= prev[0]) info.inBps = (bytes[0] - prev[0]) * 1000L / dt;
                            if (bytes[1] >= prev[1]) info.outBps = (bytes[1] - prev[1]) * 1000L / dt;
                        }
                        lastDevBytes.put(ip, new long[]{bytes[0], bytes[1], now});
                    }
                }
                Long drops = blockDrops.get(rule.mac);
                if (drops != null) info.drops = drops;
                out.add(info);
            }
        }

        Collections.sort(out, (a, b) -> {
            if (a.online != b.online) return a.online ? -1 : 1;
            if (a.blocked != b.blocked) return a.blocked ? -1 : 1;
            return Long.compare(b.lastSeen, a.lastSeen);
        });
        return out;
    }

    private void syncKernelRules(
            String apIface,
            String uplinkIface,
            HotspotConfig cfg,
            StealthConfig stealth,
            Map<String, NeighborEntry> discovered) {
        StringBuilder script = new StringBuilder(1024);
        // Setup chains idempotently
        script.append("iptables -N KWIFI_BLOCK 2>/dev/null || true\n");
        script.append("iptables -F KWIFI_BLOCK\n");
        script.append("iptables -C FORWARD -j KWIFI_BLOCK 2>/dev/null || iptables -I FORWARD 1 -j KWIFI_BLOCK\n");
        script.append("iptables -C INPUT -j KWIFI_BLOCK 2>/dev/null || iptables -I INPUT 1 -j KWIFI_BLOCK\n");

        script.append("ip6tables -N KWIFI_BLOCK 2>/dev/null || true\n");
        script.append("ip6tables -F KWIFI_BLOCK 2>/dev/null || true\n");
        script.append("ip6tables -C FORWARD -j KWIFI_BLOCK 2>/dev/null || ip6tables -I FORWARD 1 -j KWIFI_BLOCK 2>/dev/null || true\n");

        script.append("iptables -N KWIFI_ACCT 2>/dev/null || true\n");
        script.append("iptables -F KWIFI_ACCT\n");
        script.append("iptables -C FORWARD -j KWIFI_ACCT 2>/dev/null || iptables -I FORWARD 2 -j KWIFI_ACCT\n");

        script.append("iptables -N KWIFI_STEALTH 2>/dev/null || true\n");
        script.append("iptables -F KWIFI_STEALTH\n");
        script.append("iptables -C FORWARD -j KWIFI_STEALTH 2>/dev/null || iptables -I FORWARD 2 -j KWIFI_STEALTH\n");

        script.append("ip6tables -N KWIFI_STEALTH 2>/dev/null || true\n");
        script.append("ip6tables -F KWIFI_STEALTH 2>/dev/null || true\n");
        script.append("ip6tables -C FORWARD -j KWIFI_STEALTH 2>/dev/null || ip6tables -I FORWARD 2 -j KWIFI_STEALTH 2>/dev/null || true\n");

        script.append("iptables -t mangle -N KWIFI_TTL 2>/dev/null || true\n");
        script.append("iptables -t mangle -F KWIFI_TTL\n");
        script.append("iptables -t mangle -C POSTROUTING -j KWIFI_TTL 2>/dev/null || iptables -t mangle -I POSTROUTING 1 -j KWIFI_TTL 2>/dev/null || true\n");

        script.append("iptables -N KWIFI_LIMIT 2>/dev/null || true\n");
        script.append("iptables -F KWIFI_LIMIT\n");
        script.append("iptables -C FORWARD -j KWIFI_LIMIT 2>/dev/null || iptables -I FORWARD 3 -j KWIFI_LIMIT\n");

        // Stealth rules
        if (!apIface.isEmpty()) {
            if (stealth.blockIpv6) {
                script.append("ip6tables -A KWIFI_STEALTH -i ").append(apIface).append(" -j DROP 2>/dev/null || true\n");
                script.append("ip6tables -A KWIFI_STEALTH -o ").append(apIface).append(" -j DROP 2>/dev/null || true\n");
            }
            if (stealth.blockMulticast) {
                script.append("iptables -A KWIFI_STEALTH -i ").append(apIface).append(" -p udp -m multiport --dports 5353,5355,137:138,1900 -j DROP\n");
                script.append("iptables -A KWIFI_STEALTH -o ").append(apIface).append(" -p udp -m multiport --dports 5353,5355,137:138,1900 -j DROP\n");
            }
            if (stealth.ttlMode == 64 || stealth.ttlMode == 128) {
                String outMatch = uplinkIface.isEmpty() ? "" : (" -o " + uplinkIface);
                script.append("iptables -t mangle -A KWIFI_TTL").append(outMatch)
                        .append(" -j TTL --ttl-set ").append(stealth.ttlMode).append(" 2>/dev/null || true\n");
            }
        }

        // Per-client accounting & blocking
        List<DeviceRule> snapshotRules;
        synchronized (stateLock) {
            snapshotRules = new ArrayList<>(rules.values());
        }
        for (DeviceRule r : snapshotRules) {
            if (r.blocked) {
                script.append("iptables -A KWIFI_BLOCK -m mac --mac-source ").append(r.mac).append(" -j DROP\n");
                script.append("ip6tables -A KWIFI_BLOCK -m mac --mac-source ").append(r.mac).append(" -j DROP 2>/dev/null || true\n");
                NeighborEntry ne = discovered.get(r.mac);
                String ip = ne != null && !ne.ip.isEmpty() ? ne.ip : r.lastIp;
                if (ip != null && !ip.isEmpty()) {
                    script.append("iptables -A KWIFI_BLOCK -s ").append(ip).append(" -j DROP\n");
                    script.append("iptables -A KWIFI_BLOCK -d ").append(ip).append(" -j DROP\n");
                }
            }
            NeighborEntry ne = discovered.get(r.mac);
            if (ne != null && !ne.ip.isEmpty()) {
                script.append("iptables -A KWIFI_ACCT -d ").append(ne.ip).append(" -j RETURN\n");
                script.append("iptables -A KWIFI_ACCT -s ").append(ne.ip).append(" -j RETURN\n");
            }
        }

        // Traffic shaping: prefer tc HTB, fallback to iptables hashlimit
        if (!apIface.isEmpty()) {
            if (tcHtbSupported == null) {
                ExecResult tcTest = priv.execRootOnly("which tc >/dev/null 2>&1 && tc qdisc show dev " + apIface, 2000);
                tcHtbSupported = tcTest.ok();
            }
            boolean appliedTc = false;
            if (Boolean.TRUE.equals(tcHtbSupported)) {
                StringBuilder tc = new StringBuilder();
                tc.append("tc qdisc del dev ").append(apIface).append(" root 2>/dev/null || true\n");
                int totalKbps = cfg.totalMbps > 0 ? Math.max(100, (int) Math.round(cfg.totalMbps * 1000)) : 1000000;
                tc.append("tc qdisc add dev ").append(apIface).append(" root handle 1: htb default 30\n");
                tc.append("tc class add dev ").append(apIface).append(" parent 1: classid 1:1 htb rate ")
                        .append(totalKbps).append("kbit\n");
                for (int p = 1; p <= 5; p++) {
                    int cid = p * 10;
                    tc.append("tc class add dev ").append(apIface).append(" parent 1:1 classid 1:").append(cid)
                            .append(" htb rate ").append(Math.max(64, totalKbps / 10)).append("kbit ceil ")
                            .append(totalKbps).append("kbit prio ").append(p).append('\n');
                }
                int idx = 100;
                for (DeviceRule r : snapshotRules) {
                    NeighborEntry ne = discovered.get(r.mac);
                    if (ne == null || ne.ip.isEmpty() || r.blocked) continue;
                    if (r.downMbps > 0 || r.prio != 3) {
                        int cid = idx++;
                        int ceilKbps = r.downMbps > 0 ? Math.max(64, (int) Math.round(r.downMbps * 1000)) : totalKbps;
                        int rateKbps = Math.max(64, Math.min(ceilKbps, totalKbps / 8));
                        tc.append("tc class add dev ").append(apIface).append(" parent 1:1 classid 1:").append(cid)
                                .append(" htb rate ").append(rateKbps).append("kbit ceil ").append(ceilKbps)
                                .append("kbit prio ").append(r.prio).append('\n');
                        tc.append("tc filter add dev ").append(apIface).append(" protocol ip parent 1:0 prio ")
                                .append(r.prio).append(" u32 match ip dst ").append(ne.ip)
                                .append(" flowid 1:").append(cid).append('\n');
                    }
                }
                ExecResult tcRes = priv.execRootOnly(tc.toString(), 4000);
                if (tcRes.ok()) {
                    appliedTc = true;
                    detectedShapingBackend = "tc HTB";
                }
            }
            if (!appliedTc) {
                detectedShapingBackend = "iptables hashlimit";
                for (DeviceRule r : snapshotRules) {
                    NeighborEntry ne = discovered.get(r.mac);
                    if (ne == null || ne.ip.isEmpty() || r.blocked) continue;
                    if (r.downMbps > 0) {
                        long kbPerSec = Math.max(8, Math.round(r.downMbps * 125.0));
                        script.append("iptables -A KWIFI_LIMIT -d ").append(ne.ip)
                                .append(" -m hashlimit --hashlimit-name kw_d_").append(ne.ip.replace('.', '_'))
                                .append(" --hashlimit-above ").append(kbPerSec).append("kb/s --hashlimit-burst ")
                                .append(Math.max(16, kbPerSec / 2)).append("kb -j DROP 2>/dev/null || true\n");
                    }
                    if (r.upMbps > 0) {
                        long kbPerSec = Math.max(8, Math.round(r.upMbps * 125.0));
                        script.append("iptables -A KWIFI_LIMIT -s ").append(ne.ip)
                                .append(" -m hashlimit --hashlimit-name kw_u_").append(ne.ip.replace('.', '_'))
                                .append(" --hashlimit-above ").append(kbPerSec).append("kb/s --hashlimit-burst ")
                                .append(Math.max(16, kbPerSec / 2)).append("kb -j DROP 2>/dev/null || true\n");
                    }
                }
            }
        }
        priv.execRootOnly(script.toString(), 5000);
    }

    private IfaceState detectInterfaces(PrivilegeMode mode) {
        IfaceState st = new IfaceState();
        if (mode == PrivilegeMode.ROOT || mode == PrivilegeMode.SHIZUKU) {
            ExecResult addrRes = priv.execPrivileged("ip -o -4 addr show up 2>/dev/null", 2000);
            if (addrRes.ok()) {
                for (String line : addrRes.out.split("\n")) {
                    String[] tok = line.trim().split("\\s+");
                    if (tok.length < 4) continue;
                    String dev = tok[1];
                    String ipCidr = tok[3];
                    String ip = ipCidr.split("/")[0];
                    if ("lo".equals(dev)) continue;
                    if (isLikelyApIface(dev, ip)) {
                        st.apIface = dev;
                        st.apActive = true;
                    } else if (st.uplinkIface.isEmpty() && isLikelyUplinkIface(dev)) {
                        st.uplinkIface = dev;
                        st.uplinkIp = ip;
                    }
                }
            }
            ExecResult wifiRes = priv.execPrivileged("cmd wifi status 2>/dev/null | head -n 40", 2000);
            if (wifiRes.ok()) {
                for (String line : wifiRes.out.split("\n")) {
                    String t = line.trim();
                    if (t.contains("SoftAp") && (t.contains("STARTED") || t.contains("enabled"))) {
                        st.apActive = true;
                    }
                    int idx = t.indexOf("SSID:");
                    if (idx >= 0) {
                        String val = t.substring(idx + 5).trim().replace("\"", "");
                        if (!val.isEmpty() && !val.equals("<unknown ssid>")) st.detectedSsid = val;
                    }
                }
            }
        }

        if (st.apIface.isEmpty() || st.uplinkIface.isEmpty()) {
            try {
                Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
                while (nics != null && nics.hasMoreElements()) {
                    NetworkInterface nic = nics.nextElement();
                    if (!nic.isUp() || nic.isLoopback()) continue;
                    String dev = nic.getName();
                    String ipv4 = "";
                    Enumeration<InetAddress> addrs = nic.getInetAddresses();
                    while (addrs.hasMoreElements()) {
                        InetAddress a = addrs.nextElement();
                        if (a instanceof Inet4Address) {
                            ipv4 = a.getHostAddress();
                            break;
                        }
                    }
                    if (st.apIface.isEmpty() && isLikelyApIface(dev, ipv4)) {
                        st.apIface = dev;
                        st.apActive = true;
                    } else if (st.uplinkIface.isEmpty() && isLikelyUplinkIface(dev)) {
                        st.uplinkIface = dev;
                        st.uplinkIp = ipv4;
                    }
                }
            } catch (Exception ignored) {}
        }

        if (!st.apActive) {
            st.apActive = isWifiApEnabledByReflection();
        }
        return st;
    }

    private boolean isWifiApEnabledByReflection() {
        try {
            WifiManager wm = (WifiManager) appContext.getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return false;
            Method m = wm.getClass().getMethod("isWifiApEnabled");
            Object res = m.invoke(wm);
            return Boolean.TRUE.equals(res);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private Map<String, NeighborEntry> discoverNeighbors(PrivilegeMode mode, String apIface) {
        Map<String, NeighborEntry> map = new LinkedHashMap<>();
        Map<String, String> leasesByMac = Collections.emptyMap();

        if (mode == PrivilegeMode.ROOT || mode == PrivilegeMode.SHIZUKU) {
            String cmd = apIface.isEmpty()
                    ? "ip neigh show 2>/dev/null"
                    : "ip neigh show dev " + apIface + " 2>/dev/null";
            ExecResult neigh = priv.execPrivileged(cmd, 2000);
            if (neigh.ok()) {
                map.putAll(parseIpNeigh(neigh.out));
            }
            ExecResult leaseRes = priv.execPrivileged(
                    "cat /data/misc/dhcp/dnsmasq.leases 2>/dev/null || dumpsys connectivity tethering 2>/dev/null", 2000);
            if (leaseRes.ok()) {
                leasesByMac = parseDhcpLeases(leaseRes.out);
            }
        }

        if (map.isEmpty()) {
            String arp = readFileOrCmd("/proc/net/arp", mode);
            map.putAll(parseProcNetArp(arp, apIface));
        }

        for (Map.Entry<String, NeighborEntry> e : map.entrySet()) {
            String host = leasesByMac.get(e.getKey());
            if (host != null && !host.isEmpty() && e.getValue().hostname.isEmpty()) {
                e.getValue().hostname = host;
            }
        }
        return map;
    }

    private String readFileOrCmd(String path, PrivilegeMode mode) {
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            StringBuilder sb = new StringBuilder(1024);
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (Exception ignored) {
            if (mode == PrivilegeMode.ROOT || mode == PrivilegeMode.SHIZUKU) {
                return priv.execPrivileged("cat " + path + " 2>/dev/null", 1500).out;
            }
            return "";
        }
    }

    private void addLog(String msg) {
        String ts = new java.text.SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new java.util.Date());
        synchronized (stateLock) {
            if (logs.size() >= LOG_CAP) logs.removeFirst();
            logs.addLast("[" + ts + "] " + msg);
        }
    }

    private static boolean isLikelyApIface(String dev, String ip) {
        String d = dev.toLowerCase(Locale.ROOT);
        if (d.startsWith("ap") || d.startsWith("softap") || d.startsWith("swlan")) return true;
        if ("wlan1".equals(d) || "wlan2".equals(d)) return true;
        return d.startsWith("wlan") && ip != null && (ip.startsWith("192.168.43.") || ip.startsWith("192.168.") && ip.endsWith(".1"));
    }

    private static boolean isLikelyUplinkIface(String dev) {
        String d = dev.toLowerCase(Locale.ROOT);
        return d.startsWith("rmnet") || d.startsWith("ccmni") || d.equals("wlan0") || d.startsWith("eth");
    }

    private static String shellQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    private static String trimOneLine(String raw, String fallback) {
        if (raw == null) return fallback;
        String s = raw.replace('\n', ' ').trim();
        if (s.isEmpty()) return fallback;
        return s.length() > 100 ? s.substring(0, 100) : s;
    }

    // ---------------- Pure Static Parsers (Unit-Testable) ----------------

    public static final class NeighborEntry {
        public final String mac;
        public final String ip;
        public String hostname = "";

        public NeighborEntry(String mac, String ip) {
            this.mac = mac;
            this.ip = ip;
        }
    }

    private static final class IfaceState {
        boolean apActive = false;
        String apIface = "";
        String uplinkIface = "";
        String uplinkIp = "";
        String detectedSsid = "";
    }

    public static Map<String, long[]> parseProcNetDev(String content) {
        Map<String, long[]> map = new HashMap<>();
        if (content == null || content.isEmpty()) return map;
        for (String line : content.split("\n")) {
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String iface = line.substring(0, colon).trim();
            String rest = line.substring(colon + 1).trim();
            String[] cols = rest.split("\\s+");
            if (cols.length < 10) continue;
            try {
                long rxBytes = Long.parseLong(cols[0]);
                long txBytes = Long.parseLong(cols[8]);
                map.put(iface, new long[]{rxBytes, txBytes});
            } catch (NumberFormatException ignored) {}
        }
        return map;
    }

    public static Map<String, NeighborEntry> parseIpNeigh(String content) {
        Map<String, NeighborEntry> map = new LinkedHashMap<>();
        if (content == null || content.isEmpty()) return map;
        for (String line : content.split("\n")) {
            String[] tok = line.trim().split("\\s+");
            if (tok.length < 4) continue;
            String ip = tok[0];
            if (ip.contains(":")) continue; // focus on IPv4 neighbors
            String mac = "";
            String state = tok[tok.length - 1].toUpperCase(Locale.ROOT);
            if ("FAILED".equals(state)) continue;
            for (int i = 0; i < tok.length - 1; i++) {
                if ("lladdr".equals(tok[i])) {
                    mac = ConfigStore.normalizeMac(tok[i + 1]);
                    break;
                }
            }
            if (!mac.isEmpty() && !mac.equals("00:00:00:00:00:00")) {
                map.put(mac, new NeighborEntry(mac, ip));
            }
        }
        return map;
    }

    public static Map<String, NeighborEntry> parseProcNetArp(String content, String filterIface) {
        Map<String, NeighborEntry> map = new LinkedHashMap<>();
        if (content == null || content.isEmpty()) return map;
        String[] lines = content.split("\n");
        for (int i = 1; i < lines.length; i++) {
            String[] tok = lines[i].trim().split("\\s+");
            if (tok.length < 6) continue;
            String ip = tok[0];
            String flags = tok[2];
            String mac = ConfigStore.normalizeMac(tok[3]);
            String dev = tok[5];
            if ("0x0".equals(flags) || mac.isEmpty() || "00:00:00:00:00:00".equals(mac)) continue;
            if (filterIface != null && !filterIface.isEmpty() && !filterIface.equals(dev)) continue;
            map.put(mac, new NeighborEntry(mac, ip));
        }
        return map;
    }

    public static Map<String, String> parseDhcpLeases(String content) {
        Map<String, String> map = new HashMap<>();
        if (content == null || content.isEmpty()) return map;
        for (String line : content.split("\n")) {
            String[] tok = line.trim().split("\\s+");
            // dnsmasq format: <expiry> <mac> <ip> <hostname> <client-id>
            if (tok.length >= 4 && tok[1].contains(":") && tok[2].contains(".")) {
                String mac = ConfigStore.normalizeMac(tok[1]);
                String host = DeviceIdentifier.cleanHostname(tok[3]);
                if (!mac.isEmpty() && !host.isEmpty()) {
                    map.put(mac, host);
                }
            }
        }
        return map;
    }

    public static Map<String, long[]> parseIptablesCounters(String content) {
        Map<String, long[]> map = new HashMap<>();
        if (content == null || content.isEmpty()) return map;
        for (String line : content.split("\n")) {
            String[] tok = line.trim().split("\\s+");
            if (tok.length < 9) continue;
            if (!Character.isDigit(tok[0].charAt(0))) continue;
            try {
                long bytes = Long.parseLong(tok[1]);
                String src = tok[7];
                String dst = tok[8];
                if (!"0.0.0.0/0".equals(dst)) {
                    long[] arr = map.computeIfAbsent(dst, k -> new long[2]);
                    arr[0] += bytes; // downBytes
                } else if (!"0.0.0.0/0".equals(src)) {
                    long[] arr = map.computeIfAbsent(src, k -> new long[2]);
                    arr[1] += bytes; // upBytes
                }
            } catch (NumberFormatException ignored) {}
        }
        return map;
    }

    public static Map<String, Long> parseBlockDrops(String content) {
        Map<String, Long> map = new HashMap<>();
        if (content == null || content.isEmpty()) return map;
        for (String line : content.split("\n")) {
            String t = line.trim();
            int macIdx = t.indexOf("MAC ");
            if (macIdx < 0) continue;
            String[] tok = t.split("\\s+");
            if (tok.length < 2) continue;
            try {
                long pkts = Long.parseLong(tok[0]);
                String afterMac = t.substring(macIdx + 4).trim();
                String mac = ConfigStore.normalizeMac(afterMac.split("\\s+")[0]);
                if (!mac.isEmpty()) {
                    map.put(mac, map.getOrDefault(mac, 0L) + pkts);
                }
            } catch (NumberFormatException ignored) {}
        }
        return map;
    }

    public static String formatRate(long bps) {
        if (bps <= 0) return "0 B/s";
        final String[] units = {"B/s", "KB/s", "MB/s", "GB/s"};
        double val = bps;
        int idx = 0;
        while (val >= 1024.0 && idx < units.length - 1) {
            val /= 1024.0;
            idx++;
        }
        if (idx == 0) return bps + " B/s";
        return val >= 100 ? String.format(Locale.ROOT, "%.0f %s", val, units[idx])
                : String.format(Locale.ROOT, "%.1f %s", val, units[idx]);
    }
}
