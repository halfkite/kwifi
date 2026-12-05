package com.halfkite.kwifi.core;

import android.content.Context;
import android.content.SharedPreferences;
import com.halfkite.kwifi.core.Models.DeviceRule;
import com.halfkite.kwifi.core.Models.HotspotConfig;
import com.halfkite.kwifi.core.Models.StealthConfig;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

public final class ConfigStore {
    private static final String PREF = "kwifi_store";
    private static final String KEY_HOTSPOT = "hotspot";
    private static final String KEY_STEALTH = "stealth";
    private static final String KEY_DEVICES = "devices";
    private static final String KEY_THEME = "theme";
    private static final String KEY_GUARD = "guard";

    public static final String THEME_SYSTEM = "system";
    public static final String THEME_LIGHT = "light";
    public static final String THEME_DARK = "dark";

    private final SharedPreferences prefs;

    public ConfigStore(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public synchronized HotspotConfig getHotspotConfig() {
        HotspotConfig cfg = new HotspotConfig();
        String raw = prefs.getString(KEY_HOTSPOT, null);
        if (raw == null || raw.isEmpty()) return cfg;
        try {
            JSONObject o = new JSONObject(raw);
            cfg.ssid = o.optString("ssid", cfg.ssid);
            cfg.password = o.optString("password", cfg.password);
            cfg.band = o.optString("band", cfg.band);
            cfg.totalMbps = Math.max(0, o.optDouble("totalMbps", 0));
            int p = o.optInt("hostPrio", 3);
            cfg.hostPrio = (p >= 1 && p <= 5) ? p : 3;
            cfg.offlineHotspot = o.optBoolean("offlineHotspot", true);
        } catch (Exception ignored) {}
        return cfg;
    }

    public synchronized void saveHotspotConfig(HotspotConfig cfg) {
        try {
            JSONObject o = new JSONObject();
            o.put("ssid", cfg.ssid == null ? "" : cfg.ssid);
            o.put("password", cfg.password == null ? "" : cfg.password);
            o.put("band", cfg.band == null ? "auto" : cfg.band);
            o.put("totalMbps", Math.max(0, cfg.totalMbps));
            o.put("hostPrio", Math.max(1, Math.min(5, cfg.hostPrio)));
            o.put("offlineHotspot", cfg.offlineHotspot);
            prefs.edit().putString(KEY_HOTSPOT, o.toString()).apply();
        } catch (Exception ignored) {}
    }

    public synchronized StealthConfig getStealthConfig() {
        StealthConfig cfg = new StealthConfig();
        String raw = prefs.getString(KEY_STEALTH, null);
        if (raw == null || raw.isEmpty()) return cfg;
        try {
            JSONObject o = new JSONObject(raw);
            cfg.blockIpv6 = o.optBoolean("blockIpv6", false);
            cfg.blockMulticast = o.optBoolean("blockMulticast", false);
            int ttl = o.optInt("ttlMode", 0);
            cfg.ttlMode = (ttl == 64 || ttl == 128) ? ttl : 0;
        } catch (Exception ignored) {}
        return cfg;
    }

    public synchronized void saveStealthConfig(StealthConfig cfg) {
        try {
            JSONObject o = new JSONObject();
            o.put("blockIpv6", cfg.blockIpv6);
            o.put("blockMulticast", cfg.blockMulticast);
            o.put("ttlMode", (cfg.ttlMode == 64 || cfg.ttlMode == 128) ? cfg.ttlMode : 0);
            prefs.edit().putString(KEY_STEALTH, o.toString()).apply();
        } catch (Exception ignored) {}
    }

    public synchronized Map<String, DeviceRule> getDeviceRules() {
        Map<String, DeviceRule> map = new LinkedHashMap<>();
        String raw = prefs.getString(KEY_DEVICES, null);
        if (raw == null || raw.isEmpty()) return map;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String mac = normalizeMac(o.optString("mac", ""));
                if (mac.isEmpty()) continue;
                DeviceRule r = new DeviceRule();
                r.mac = mac;
                r.alias = o.optString("alias", "");
                r.note = o.optString("note", "");
                r.downMbps = Math.max(0, o.optDouble("downMbps", 0));
                r.upMbps = Math.max(0, o.optDouble("upMbps", 0));
                int p = o.optInt("prio", 3);
                r.prio = (p >= 1 && p <= 5) ? p : 3;
                r.blocked = o.optBoolean("blocked", false);
                r.lastSeen = o.optLong("lastSeen", 0);
                r.lastIp = o.optString("lastIp", "");
                r.lastHostname = o.optString("lastHostname", "");
                map.put(mac, r);
            }
        } catch (Exception ignored) {}
        return map;
    }

    public synchronized void saveDeviceRules(Map<String, DeviceRule> rules) {
        try {
            JSONArray arr = new JSONArray();
            for (DeviceRule r : rules.values()) {
                if (r.mac == null || r.mac.isEmpty()) continue;
                JSONObject o = new JSONObject();
                o.put("mac", normalizeMac(r.mac));
                o.put("alias", r.alias == null ? "" : r.alias);
                o.put("note", r.note == null ? "" : r.note);
                o.put("downMbps", Math.max(0, r.downMbps));
                o.put("upMbps", Math.max(0, r.upMbps));
                o.put("prio", Math.max(1, Math.min(5, r.prio)));
                o.put("blocked", r.blocked);
                o.put("lastSeen", r.lastSeen);
                o.put("lastIp", r.lastIp == null ? "" : r.lastIp);
                o.put("lastHostname", r.lastHostname == null ? "" : r.lastHostname);
                arr.put(o);
            }
            prefs.edit().putString(KEY_DEVICES, arr.toString()).apply();
        } catch (Exception ignored) {}
    }

    public String getThemeMode() {
        String v = prefs.getString(KEY_THEME, THEME_SYSTEM);
        if (THEME_LIGHT.equals(v) || THEME_DARK.equals(v)) return v;
        return THEME_SYSTEM;
    }

    public void setThemeMode(String mode) {
        String v = (THEME_LIGHT.equals(mode) || THEME_DARK.equals(mode)) ? mode : THEME_SYSTEM;
        prefs.edit().putString(KEY_THEME, v).apply();
    }

    public boolean isGuardEnabled() {
        return prefs.getBoolean(KEY_GUARD, false);
    }

    public void setGuardEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_GUARD, enabled).apply();
    }

    public static String normalizeMac(String mac) {
        if (mac == null) return "";
        return mac.trim().replace('-', ':').toLowerCase(Locale.ROOT);
    }
}
