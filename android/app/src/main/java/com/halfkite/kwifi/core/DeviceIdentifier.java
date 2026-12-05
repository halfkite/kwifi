package com.halfkite.kwifi.core;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public final class DeviceIdentifier {
    private DeviceIdentifier() {}

    public static final class Identification {
        public final String displayName;
        public final String kind;
        public final String model;
        public final String icon;
        public final boolean randomMac;

        public Identification(String displayName, String kind, String model, String icon, boolean randomMac) {
            this.displayName = displayName;
            this.kind = kind;
            this.model = model;
            this.icon = icon;
            this.randomMac = randomMac;
        }
    }

    private static final Map<String, String> OUI_MAP = new HashMap<>();
    static {
        OUI_MAP.put("FC:43:45", "小米/红米设备");
        OUI_MAP.put("28:6C:07", "小米设备");
        OUI_MAP.put("64:CC:2E", "小米设备");
        OUI_MAP.put("78:11:DC", "小米设备");
        OUI_MAP.put("34:CE:00", "小米设备");
        OUI_MAP.put("50:64:2B", "小米设备");
        OUI_MAP.put("AC:C1:EE", "小米设备");
        OUI_MAP.put("04:CF:8C", "小米设备");
        OUI_MAP.put("F0:B4:29", "小米设备");
        OUI_MAP.put("8C:BE:BE", "小米设备");
        OUI_MAP.put("00:1E:C2", "苹果设备");
        OUI_MAP.put("3C:15:C2", "苹果设备");
        OUI_MAP.put("A4:83:E7", "苹果设备");
        OUI_MAP.put("F0:18:98", "苹果设备");
        OUI_MAP.put("DC:A9:04", "苹果设备");
        OUI_MAP.put("28:CF:E9", "苹果设备");
        OUI_MAP.put("00:E0:FC", "华为设备");
        OUI_MAP.put("24:09:95", "华为设备");
        OUI_MAP.put("48:DB:50", "华为设备");
        OUI_MAP.put("88:28:B3", "华为设备");
        OUI_MAP.put("E0:24:7F", "华为设备");
        OUI_MAP.put("D4:6A:6A", "荣耀设备");
        OUI_MAP.put("1C:B7:2C", "联想设备");
        OUI_MAP.put("54:EE:75", "联想设备");
        OUI_MAP.put("C8:5B:76", "联想设备");
        OUI_MAP.put("98:FA:9B", "联想设备");
        OUI_MAP.put("18:3A:2D", "三星设备");
        OUI_MAP.put("3C:A1:0D", "三星设备");
        OUI_MAP.put("40:4E:36", "OPPO 设备");
        OUI_MAP.put("A8:2B:B9", "OPPO 设备");
        OUI_MAP.put("34:80:B3", "vivo 设备");
        OUI_MAP.put("84:9F:B5", "vivo 设备");
        OUI_MAP.put("98:B6:E9", "任天堂主机");
        OUI_MAP.put("00:D9:D1", "PlayStation");
    }

    public static String cleanHostname(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        while (s.endsWith(".")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        String lower = s.toLowerCase(Locale.ROOT);
        for (String suf : new String[]{".mshome.net", ".local", ".lan"}) {
            if (lower.endsWith(suf)) {
                s = s.substring(0, s.length() - suf.length());
                lower = s.toLowerCase(Locale.ROOT);
                break;
            }
        }
        if (s.isEmpty() || isIpv4(s) || "localhost".equals(lower) || "unknown".equals(lower) || "*".equals(s)) {
            return "";
        }
        return s;
    }

    public static boolean isRandomMac(String mac) {
        if (mac == null || mac.length() < 2) return false;
        char c = Character.toUpperCase(mac.charAt(1));
        return c == '2' || c == '6' || c == 'A' || c == 'E';
    }

    public static String lookupOuiBrand(String mac) {
        if (mac == null || mac.length() < 8 || isRandomMac(mac)) return "";
        String key = mac.substring(0, 8).replace('-', ':').toUpperCase(Locale.ROOT);
        String brand = OUI_MAP.get(key);
        return brand != null ? brand : "";
    }

    public static Identification identify(String mac, String rawHostname, String alias) {
        boolean random = isRandomMac(mac);
        String host = cleanHostname(rawHostname);
        String model = prettifyHostname(host);
        String brand = lookupOuiBrand(mac);

        String display;
        if (alias != null && !alias.trim().isEmpty()) {
            display = alias.trim();
        } else if (!model.isEmpty()) {
            display = model;
        } else if (!brand.isEmpty()) {
            display = brand;
        } else if (random) {
            display = "隐私随机地址设备";
        } else {
            display = "未知设备";
        }

        String[] kindIcon = classify(host, model.isEmpty() ? display : model);
        return new Identification(display, kindIcon[0], model, kindIcon[1], random);
    }

    private static String prettifyHostname(String host) {
        if (host.isEmpty()) return "";
        String lower = host.toLowerCase(Locale.ROOT);

        if (lower.startsWith("iphone")) return formatPrefixed("iPhone", host.substring(6));
        if (lower.startsWith("ipad")) return formatPrefixed("iPad", host.substring(4));
        if (lower.startsWith("macbook")) return formatPrefixed("MacBook", host.substring(7));
        if (lower.startsWith("redmi")) return formatPrefixed("Redmi", host.substring(5));
        if (lower.startsWith("xiaomi")) return formatPrefixed("小米", host.substring(6));
        if (lower.startsWith("mi-") || lower.startsWith("mi_")) return formatPrefixed("小米", host.substring(3));
        if (lower.startsWith("huawei")) return formatPrefixed("华为", host.substring(6));
        if (lower.startsWith("honor")) return formatPrefixed("荣耀", host.substring(5));
        if (lower.startsWith("oppo")) return formatPrefixed("OPPO", host.substring(4));
        if (lower.startsWith("vivo")) return formatPrefixed("vivo", host.substring(4));
        if (lower.startsWith("oneplus")) return formatPrefixed("一加", host.substring(7));
        if (lower.startsWith("galaxy")) return formatPrefixed("Galaxy", host.substring(6));
        if (lower.startsWith("pixel")) return formatPrefixed("Pixel", host.substring(5));
        if (lower.startsWith("thinkpad")) return formatPrefixed("ThinkPad", host.substring(8));
        if (lower.startsWith("matebook")) return formatPrefixed("MateBook", host.substring(8));
        if (lower.startsWith("matepad")) return formatPrefixed("MatePad", host.substring(7));
        if (lower.contains("pingban") || lower.contains("ping-ban")) {
            return "平板设备 (" + host + ")";
        }
        return formatTokens(host);
    }

    private static String formatPrefixed(String prefix, String rest) {
        String suf = formatTokens(rest);
        return suf.isEmpty() ? prefix : prefix + " " + suf;
    }

    private static String formatTokens(String src) {
        if (src == null || src.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(src.length() + 4);
        char prev = 0;
        for (int i = 0; i < src.length(); i++) {
            char ch = src.charAt(i);
            if (ch == '-' || ch == '_' || ch == ' ') {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ') {
                    sb.append(' ');
                    prev = ' ';
                }
                continue;
            }
            if (sb.length() > 0 && Character.isLowerCase(prev) && Character.isUpperCase(ch)
                    && sb.charAt(sb.length() - 1) != ' ') {
                sb.append(' ');
            }
            sb.append(ch);
            prev = ch;
        }
        return sb.toString().trim();
    }

    private static String[] classify(String raw, String display) {
        String s1 = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        String s2 = display == null ? "" : display.toLowerCase(Locale.ROOT);

        if (s1.contains("ipad") || s1.contains("ping-ban") || s1.contains("pingban")
                || s1.contains("matepad") || s1.contains("surface-go") || s2.contains("平板")) {
            return new String[]{"平板", "tablet"};
        }
        if (s1.contains("macbook") || s1.contains("imac") || s1.contains("desktop-")
                || s1.contains("laptop-") || s1.contains("win-") || s1.contains("thinkpad")
                || s1.contains("matebook") || s1.contains("magicbook") || s1.contains("redmibook")
                || s1.contains("xiaoxin") || s1.contains("surface") || s1.contains("notebook")
                || s2.contains("电脑")) {
            return new String[]{"电脑", "laptop"};
        }
        if (s1.contains("pad") || s1.contains("tab")) {
            return new String[]{"平板", "tablet"};
        }
        if (s1.contains("nintendo") || s1.contains("switch") || s1.contains("playstation")
                || s1.contains("ps5") || s1.contains("ps4") || s1.contains("xbox")
                || s1.contains("steamdeck") || s2.contains("主机")) {
            return new String[]{"主机", "console"};
        }
        if (s1.contains("iphone") || s1.contains("redmi") || s1.contains("xiaomi")
                || s1.contains("huawei") || s1.contains("honor") || s1.contains("oppo")
                || s1.contains("vivo") || s1.contains("oneplus") || s1.contains("pixel")
                || s1.contains("galaxy") || s1.contains("android") || s2.contains("手机")) {
            return new String[]{"手机", "phone"};
        }
        return new String[]{"设备", "device"};
    }

    private static boolean isIpv4(String s) {
        String[] parts = s.split("\\.");
        if (parts.length != 4) return false;
        try {
            for (String p : parts) {
                int v = Integer.parseInt(p);
                if (v < 0 || v > 255) return false;
            }
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
