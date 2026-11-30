/*
 * devid.c - device hostname resolution & smart model identification.
 *
 * Sources:
 *   1. Windows ICS lease table (%SystemRoot%\System32\drivers\etc\hosts.ics)
 *   2. Non-blocking reverse DNS (getnameinfo on a background thread)
 *   3. Known model codes, Chinese pinyin hostnames, brand rules, and MAC OUI
 */

#define WIN32_LEAN_AND_MEAN
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <ctype.h>

#include "devid.h"

#define MAX_ICS_ENTRIES  128
#define MAX_RDNS_ENTRIES 64

typedef struct {
    char ip[40];
    char hostname[128];
    long long stamp;
} ics_entry_t;

typedef struct {
    char ip[40];
    char hostname[128];
    DWORD resolved_tick;
    int pending;
} rdns_entry_t;

static CRITICAL_SECTION g_cs;
static int g_inited = 0;

static ics_entry_t g_ics[MAX_ICS_ENTRIES];
static int g_ics_count = 0;
static ULONGLONG g_ics_mtime = 0;

static rdns_entry_t g_rdns[MAX_RDNS_ENTRIES];
static int g_rdns_count = 0;
static HANDLE g_rdns_event = NULL;
static HANDLE g_rdns_thread = NULL;

static void safe_copy(char *dst, size_t cap, const char *src)
{
    if (!dst || cap == 0) return;
    if (!src) { dst[0] = 0; return; }
    size_t n = strlen(src);
    if (n >= cap) n = cap - 1;
    memcpy(dst, src, n);
    dst[n] = 0;
}

static int ends_with_ci(const char *s, const char *suffix)
{
    size_t slen = strlen(s);
    size_t flen = strlen(suffix);
    if (slen < flen) return 0;
    return _stricmp(s + slen - flen, suffix) == 0;
}

static const char *stristr_(const char *hay, const char *needle)
{
    if (!hay || !needle || !*needle) return NULL;
    size_t nlen = strlen(needle);
    for (const char *p = hay; *p; p++) {
        if (_strnicmp(p, needle, nlen) == 0) return p;
    }
    return NULL;
}

static int is_ipv4_text(const char *s)
{
    unsigned a, b, c, d;
    char tail = 0;
    if (!s) return 0;
    if (sscanf(s, "%u.%u.%u.%u%c", &a, &b, &c, &d, &tail) != 4) return 0;
    return a <= 255 && b <= 255 && c <= 255 && d <= 255;
}

void devid_clean_hostname(const char *raw, char *out, size_t cch)
{
    if (!out || cch == 0) return;
    out[0] = 0;
    if (!raw) return;

    while (*raw == ' ' || *raw == '\t' || *raw == '\r' || *raw == '\n') raw++;
    char buf[256];
    safe_copy(buf, sizeof(buf), raw);

    size_t len = strlen(buf);
    while (len > 0 && (buf[len - 1] == ' ' || buf[len - 1] == '\t' ||
                       buf[len - 1] == '\r' || buf[len - 1] == '\n' || buf[len - 1] == '.')) {
        buf[--len] = 0;
    }

    static const char *suffixes[] = { ".mshome.net", ".local", ".lan" };
    for (int i = 0; i < 3; i++) {
        if (ends_with_ci(buf, suffixes[i])) {
            buf[strlen(buf) - strlen(suffixes[i])] = 0;
            break;
        }
    }

    if (!buf[0] || is_ipv4_text(buf)) return;
    if (_stricmp(buf, "localhost") == 0 || _stricmp(buf, "unknown") == 0) return;
    safe_copy(out, cch, buf);
}

/* ---------------- hosts.ics parser ---------------- */

static int parse_strict_ipv4(const char *line, char *ip_out, size_t ip_cap, const char **rest)
{
    unsigned a = 0, b = 0, c = 0, d = 0;
    int pos = 0;
    if (sscanf(line, "%u.%u.%u.%u%n", &a, &b, &c, &d, &pos) != 4) return 0;
    if (a > 255 || b > 255 || c > 255 || d > 255) return 0;
    if (pos <= 0 || (line[pos] != ' ' && line[pos] != '\t')) return 0;
    if (d == 1 || d == 255) return 0; /* skip ICS host & broadcast */

    _snprintf(ip_out, ip_cap, "%u.%u.%u.%u", a, b, c, d);
    *rest = line + pos;
    return 1;
}

static long long parse_ics_stamp(const char *s)
{
    const char *hash = strchr(s, '#');
    if (!hash) return 0;
    unsigned y = 0, m = 0, d = 0, hh = 0, mm = 0, ss = 0;
    int got = sscanf(hash + 1, " %u %u %u %u %u %u", &y, &m, &d, &hh, &mm, &ss);
    if (got < 3) return 0;
    return (long long)y * 10000000000LL + (long long)m * 100000000LL +
           (long long)d * 1000000LL + (long long)hh * 10000LL +
           (long long)mm * 100LL + (long long)ss;
}

void devid_refresh_hosts_ics(void)
{
    if (!g_inited) return;

    char sysroot[MAX_PATH] = {0};
    if (GetEnvironmentVariableA("SystemRoot", sysroot, MAX_PATH) == 0 || !sysroot[0]) {
        safe_copy(sysroot, sizeof(sysroot), "C:\\Windows");
    }
    char path[MAX_PATH * 2];
    _snprintf(path, sizeof(path), "%s\\System32\\drivers\\etc\\hosts.ics", sysroot);

    WIN32_FILE_ATTRIBUTE_DATA fad;
    if (!GetFileAttributesExA(path, GetFileExInfoStandard, &fad)) return;
    ULONGLONG mtime = ((ULONGLONG)fad.ftLastWriteTime.dwHighDateTime << 32) |
                      fad.ftLastWriteTime.dwLowDateTime;

    EnterCriticalSection(&g_cs);
    BOOL same = (mtime == g_ics_mtime && g_ics_count > 0);
    LeaveCriticalSection(&g_cs);
    if (same) return;

    HANDLE h = CreateFileA(path, GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE,
                           NULL, OPEN_EXISTING, 0, NULL);
    if (h == INVALID_HANDLE_VALUE) return;

    DWORD sz = GetFileSize(h, NULL);
    if (sz == 0 || sz > 256 * 1024) {
        CloseHandle(h);
        return;
    }

    char *buf = (char *)malloc(sz + 1);
    DWORD got = 0;
    if (!buf || !ReadFile(h, buf, sz, &got, NULL)) {
        free(buf);
        CloseHandle(h);
        return;
    }
    buf[got] = 0;
    CloseHandle(h);

    ics_entry_t tmp[MAX_ICS_ENTRIES];
    int count = 0;

    char *save = NULL;
    for (char *line = strtok_s(buf, "\r\n", &save); line; line = strtok_s(NULL, "\r\n", &save)) {
        char *p = line;
        while (*p == ' ' || *p == '\t') p++;
        if (!*p || *p == '#') continue;

        char ip[40] = {0};
        const char *rest = NULL;
        if (!parse_strict_ipv4(p, ip, sizeof(ip), &rest)) continue;

        while (*rest == ' ' || *rest == '\t') rest++;
        if (!*rest || *rest == '#') continue;

        char raw_host[160] = {0};
        size_t i = 0;
        while (*rest && *rest != ' ' && *rest != '\t' && *rest != '#' && i + 1 < sizeof(raw_host)) {
            raw_host[i++] = *rest++;
        }
        raw_host[i] = 0;

        char clean[128] = {0};
        devid_clean_hostname(raw_host, clean, sizeof(clean));
        if (!clean[0]) continue;

        long long stamp = parse_ics_stamp(rest);
        int idx = -1;
        for (int k = 0; k < count; k++) {
            if (strcmp(tmp[k].ip, ip) == 0) { idx = k; break; }
        }
        if (idx >= 0) {
            if (stamp >= tmp[idx].stamp) {
                safe_copy(tmp[idx].hostname, sizeof(tmp[idx].hostname), clean);
                tmp[idx].stamp = stamp;
            }
        } else if (count < MAX_ICS_ENTRIES) {
            safe_copy(tmp[count].ip, sizeof(tmp[count].ip), ip);
            safe_copy(tmp[count].hostname, sizeof(tmp[count].hostname), clean);
            tmp[count].stamp = stamp;
            count++;
        }
    }
    free(buf);

    EnterCriticalSection(&g_cs);
    memcpy(g_ics, tmp, (size_t)count * sizeof(ics_entry_t));
    g_ics_count = count;
    g_ics_mtime = mtime;
    LeaveCriticalSection(&g_cs);
}

int devid_lookup_hosts_ics(const char *ip, char *out, size_t cch)
{
    if (!out || cch == 0) return 0;
    out[0] = 0;
    if (!g_inited || !ip || !ip[0]) return 0;

    EnterCriticalSection(&g_cs);
    int found = 0;
    for (int i = 0; i < g_ics_count; i++) {
        if (strcmp(g_ics[i].ip, ip) == 0 && g_ics[i].hostname[0]) {
            safe_copy(out, cch, g_ics[i].hostname);
            found = 1;
            break;
        }
    }
    LeaveCriticalSection(&g_cs);
    return found;
}

/* ---------------- async reverse DNS ---------------- */

static DWORD WINAPI rdns_worker(LPVOID param)
{
    (void)param;
    for (;;) {
        WaitForSingleObject(g_rdns_event, INFINITE);

        for (;;) {
            char ip[40] = {0};
            EnterCriticalSection(&g_cs);
            for (int i = 0; i < g_rdns_count; i++) {
                if (g_rdns[i].pending) {
                    safe_copy(ip, sizeof(ip), g_rdns[i].ip);
                    break;
                }
            }
            LeaveCriticalSection(&g_cs);

            if (!ip[0]) break;

            struct sockaddr_in sa;
            ZeroMemory(&sa, sizeof(sa));
            sa.sin_family = AF_INET;
            char clean[128] = {0};

            if (inet_pton(AF_INET, ip, &sa.sin_addr) == 1) {
                char host[NI_MAXHOST] = {0};
                if (getnameinfo((struct sockaddr *)&sa, sizeof(sa),
                                host, sizeof(host), NULL, 0, NI_NAMEREQD) == 0) {
                    devid_clean_hostname(host, clean, sizeof(clean));
                }
            }

            DWORD now = GetTickCount();
            EnterCriticalSection(&g_cs);
            for (int i = 0; i < g_rdns_count; i++) {
                if (strcmp(g_rdns[i].ip, ip) == 0) {
                    g_rdns[i].pending = 0;
                    g_rdns[i].resolved_tick = now;
                    if (clean[0]) safe_copy(g_rdns[i].hostname, sizeof(g_rdns[i].hostname), clean);
                    break;
                }
            }
            LeaveCriticalSection(&g_cs);
        }
    }
    return 0;
}

void devid_init(void)
{
    if (g_inited) return;
    InitializeCriticalSection(&g_cs);
    g_rdns_event = CreateEventW(NULL, FALSE, FALSE, NULL);
    g_inited = 1;
    DWORD tid = 0;
    g_rdns_thread = CreateThread(NULL, 0, rdns_worker, NULL, 0, &tid);
    if (g_rdns_thread) CloseHandle(g_rdns_thread);
    devid_refresh_hosts_ics();
}

void devid_queue_rdns(const char *ip)
{
    if (!g_inited || !ip || !ip[0]) return;
    DWORD now = GetTickCount();
    int wake = 0;

    EnterCriticalSection(&g_cs);
    int idx = -1;
    for (int i = 0; i < g_rdns_count; i++) {
        if (strcmp(g_rdns[i].ip, ip) == 0) { idx = i; break; }
    }
    if (idx < 0) {
        if (g_rdns_count < MAX_RDNS_ENTRIES) {
            idx = g_rdns_count++;
            ZeroMemory(&g_rdns[idx], sizeof(rdns_entry_t));
            safe_copy(g_rdns[idx].ip, sizeof(g_rdns[idx].ip), ip);
            g_rdns[idx].pending = 1;
            wake = 1;
        }
    } else if (!g_rdns[idx].pending && !g_rdns[idx].hostname[0] &&
               (now - g_rdns[idx].resolved_tick > 30000)) {
        g_rdns[idx].pending = 1;
        wake = 1;
    }
    LeaveCriticalSection(&g_cs);

    if (wake && g_rdns_event) SetEvent(g_rdns_event);
}

int devid_lookup_rdns(const char *ip, char *out, size_t cch)
{
    if (!out || cch == 0) return 0;
    out[0] = 0;
    if (!g_inited || !ip || !ip[0]) return 0;

    EnterCriticalSection(&g_cs);
    int found = 0;
    for (int i = 0; i < g_rdns_count; i++) {
        if (strcmp(g_rdns[i].ip, ip) == 0 && g_rdns[i].hostname[0]) {
            safe_copy(out, cch, g_rdns[i].hostname);
            found = 1;
            break;
        }
    }
    LeaveCriticalSection(&g_cs);
    return found;
}

/* ---------------- model recognition & beautification ---------------- */

static void format_suffix_tokens(const char *src, char *out, size_t cch)
{
    if (!out || cch == 0) return;
    size_t w = 0;
    char prev = 0;

    for (size_t i = 0; src && src[i] && w + 2 < cch; i++) {
        char ch = src[i];
        if (ch == '-' || ch == '_' || ch == ' ') {
            if (w > 0 && out[w - 1] != ' ') {
                out[w++] = ' ';
                prev = ' ';
            }
            continue;
        }
        /* Insert space on lower->Upper transition (e.g. "banPro" -> "... Pro") */
        if (w > 0 && islower((unsigned char)prev) && isupper((unsigned char)ch) && out[w - 1] != ' ') {
            out[w++] = ' ';
        }
        out[w++] = ch;
        prev = ch;
    }
    while (w > 0 && out[w - 1] == ' ') w--;
    out[w] = 0;
}

static void append_formatted(char *dst, size_t cap, const char *prefix, const char *rest)
{
    char suf[96] = {0};
    format_suffix_tokens(rest, suf, sizeof(suf));
    if (suf[0]) _snprintf(dst, cap, "%s %s", prefix, suf);
    else safe_copy(dst, cap, prefix);
}

static int is_random_mac(const char *mac)
{
    if (!mac || strlen(mac) < 2) return 0;
    char c = (char)toupper((unsigned char)mac[1]);
    return c == '2' || c == '6' || c == 'A' || c == 'E';
}

static const char *lookup_oui_brand(const char *mac)
{
    if (!mac || strlen(mac) < 8 || is_random_mac(mac)) return NULL;
    char p[9] = {0};
    for (int i = 0; i < 8; i++) {
        p[i] = (mac[i] == '-') ? ':' : (char)toupper((unsigned char)mac[i]);
    }
    static const struct { const char *oui; const char *name; } map[] = {
        { "FC:43:45", "小米/红米设备" }, { "28:6C:07", "小米设备" },
        { "64:CC:2E", "小米设备" },      { "78:11:DC", "小米设备" },
        { "34:CE:00", "小米设备" },      { "50:64:2B", "小米设备" },
        { "AC:C1:EE", "小米设备" },      { "04:CF:8C", "小米设备" },
        { "F0:B4:29", "小米设备" },      { "8C:BE:BE", "小米设备" },
        { "00:1E:C2", "苹果设备" },      { "3C:15:C2", "苹果设备" },
        { "A4:83:E7", "苹果设备" },      { "F0:18:98", "苹果设备" },
        { "DC:A9:04", "苹果设备" },      { "28:CF:E9", "苹果设备" },
        { "00:E0:FC", "华为设备" },      { "24:09:95", "华为设备" },
        { "48:DB:50", "华为设备" },      { "88:28:B3", "华为设备" },
        { "E0:24:7F", "华为设备" },      { "D4:6A:6A", "荣耀设备" },
        { "1C:B7:2C", "联想设备" },      { "54:EE:75", "联想设备" },
        { "C8:5B:76", "联想设备" },      { "98:FA:9B", "联想设备" },
        { "18:3A:2D", "三星设备" },      { "3C:A1:0D", "三星设备" },
        { "40:4E:36", "OPPO 设备" },     { "A8:2B:B9", "OPPO 设备" },
        { "34:80:B3", "vivo 设备" },     { "84:9F:B5", "vivo 设备" },
        { "98:B6:E9", "任天堂主机" },    { "00:D9:D1", "PlayStation" }
    };
    for (size_t i = 0; i < sizeof(map) / sizeof(map[0]); i++) {
        if (strcmp(p, map[i].oui) == 0) return map[i].name;
    }
    return NULL;
}

static void classify_kind_icon(const char *raw, const char *display, char *kind, size_t kcap,
                                 char *icon, size_t icap)
{
    const char *s1 = raw ? raw : "";
    const char *s2 = display ? display : "";

    if (stristr_(s1, "ipad") || stristr_(s1, "ping-ban") || stristr_(s1, "pingban") ||
        stristr_(s1, "matepad") || stristr_(s1, "surface-go") || stristr_(s1, "pad") ||
        stristr_(s1, "tab") || strstr(s2, "平板")) {
        safe_copy(kind, kcap, "平板");
        safe_copy(icon, icap, "tablet");
        return;
    }
    if (stristr_(s1, "macbook") || stristr_(s1, "imac") || stristr_(s1, "desktop-") ||
        stristr_(s1, "laptop-") || stristr_(s1, "win-") || stristr_(s1, "thinkpad") ||
        stristr_(s1, "matebook") || stristr_(s1, "magicbook") || stristr_(s1, "redmibook") ||
        stristr_(s1, "xiaoxin") || stristr_(s1, "surface") || stristr_(s1, "notebook") ||
        strstr(s2, "电脑")) {
        safe_copy(kind, kcap, "电脑");
        safe_copy(icon, icap, "laptop");
        return;
    }
    if (stristr_(s1, "nintendo") || stristr_(s1, "switch") || stristr_(s1, "playstation") ||
        stristr_(s1, "ps5") || stristr_(s1, "ps4") || stristr_(s1, "xbox") ||
        stristr_(s1, "steamdeck") || strstr(s2, "主机")) {
        safe_copy(kind, kcap, "主机");
        safe_copy(icon, icap, "console");
        return;
    }
    if (stristr_(s1, "iphone") || stristr_(s1, "redmi") || stristr_(s1, "xiaomi") ||
        stristr_(s1, "poco") || stristr_(s1, "huawei") || stristr_(s1, "honor") ||
        stristr_(s1, "oppo") || stristr_(s1, "vivo") || stristr_(s1, "iqoo") ||
        stristr_(s1, "oneplus") || stristr_(s1, "realme") || stristr_(s1, "galaxy") ||
        stristr_(s1, "pixel") || stristr_(s1, "meizu") || stristr_(s1, "nubia") ||
        stristr_(s1, "phone") || stristr_(s1, "android") || strstr(s2, "红米") ||
        strstr(s2, "小米") || strstr(s2, "华为") || strstr(s2, "荣耀")) {
        safe_copy(kind, kcap, "手机");
        safe_copy(icon, icap, "phone");
        return;
    }
    safe_copy(kind, kcap, "设备");
    safe_copy(icon, icap, "device");
}

void devid_identify(const char *hostname, const char *mac, dev_identity_t *out)
{
    if (!out) return;
    ZeroMemory(out, sizeof(*out));
    safe_copy(out->kind, sizeof(out->kind), "设备");
    safe_copy(out->icon, sizeof(out->icon), "device");

    char clean[128] = {0};
    devid_clean_hostname(hostname, clean, sizeof(clean));

    if (!clean[0]) {
        const char *brand = lookup_oui_brand(mac);
        if (brand) {
            safe_copy(out->display_name, sizeof(out->display_name), brand);
            classify_kind_icon("", brand, out->kind, sizeof(out->kind), out->icon, sizeof(out->icon));
        }
        return;
    }

    /* 1. Known model codes */
    static const struct {
        const char *code;
        const char *name;
        const char *kind;
        const char *icon;
    } codes[] = {
        { "24117RK2CC", "红米 K80 Pro", "手机", "phone" },
        { "24127RK2CC", "红米 K80 Pro", "手机", "phone" },
        { "24122RKC7C", "红米 K80",     "手机", "phone" },
        { "23117RK66C", "红米 K70 Pro", "手机", "phone" },
        { "23113RKC6C", "红米 K70",     "手机", "phone" },
        { "24101PNB7C", "小米 15 Pro",  "手机", "phone" },
        { "2410DPN6CC", "小米 15",      "手机", "phone" },
        { "23116PN5BC", "小米 14 Pro",  "手机", "phone" },
        { "23127PN0CC", "小米 14",      "手机", "phone" },
        { "24031PN0DC", "小米 14 Ultra","手机", "phone" },
        { "24091RPADC", "小米平板 7 Pro","平板","tablet" },
        { "2410CRP4CC", "小米平板 7",   "平板", "tablet" }
    };
    for (size_t i = 0; i < sizeof(codes) / sizeof(codes[0]); i++) {
        if (stristr_(clean, codes[i].code)) {
            safe_copy(out->display_name, sizeof(out->display_name), codes[i].name);
            safe_copy(out->kind, sizeof(out->kind), codes[i].kind);
            safe_copy(out->icon, sizeof(out->icon), codes[i].icon);
            return;
        }
    }

    /* 2. Chinese pinyin device names */
    static const struct {
        const char *pat;
        const char *zh;
    } pinyin[] = {
        { "lian-xiang-xiao-xin-ping-ban", "联想小新平板" },
        { "lianxiangxiaoxinpingban",      "联想小新平板" },
        { "lian-xiang-zheng-jiu-zhe",     "联想拯救者" },
        { "xiao-mi-ping-ban",             "小米平板" },
        { "xiaomipingban",                "小米平板" },
        { "hua-wei-ping-ban",             "华为平板" },
        { "huaweipingban",                "华为平板" },
        { "rong-yao-ping-ban",            "荣耀平板" },
        { "rongyaopingban",               "荣耀平板" },
        { "hong-mi",                      "红米" },
        { "xiao-mi",                      "小米" },
        { "hua-wei",                      "华为" },
        { "rong-yao",                     "荣耀" }
    };
    int matched = 0;
    for (size_t i = 0; i < sizeof(pinyin) / sizeof(pinyin[0]); i++) {
        size_t plen = strlen(pinyin[i].pat);
        if (_strnicmp(clean, pinyin[i].pat, plen) == 0) {
            append_formatted(out->display_name, sizeof(out->display_name),
                             pinyin[i].zh, clean + plen);
            matched = 1;
            break;
        }
    }

    /* 3. Brand prefixes */
    if (!matched) {
        static const struct {
            const char *pfx;
            const char *zh;
        } brands[] = {
            { "REDMI-",   "红米" },   { "REDMI_",   "红米" },
            { "Xiaomi-",  "小米" },   { "Xiaomi_",  "小米" },
            { "MI-",      "小米" },   { "MI_",      "小米" },
            { "HUAWEI-",  "华为" },   { "HUAWEI_",  "华为" },
            { "HONOR-",   "荣耀" },   { "HONOR_",   "荣耀" },
            { "Lenovo-",  "联想" },   { "Lenovo_",  "联想" }
        };
        for (size_t i = 0; i < sizeof(brands) / sizeof(brands[0]); i++) {
            size_t plen = strlen(brands[i].pfx);
            if (_strnicmp(clean, brands[i].pfx, plen) == 0) {
                append_formatted(out->display_name, sizeof(out->display_name),
                                 brands[i].zh, clean + plen);
                matched = 1;
                break;
            }
        }
    }

    /* 4. Handle "-de-iPhone" / "-de-iPad" / generic formatting */
    if (!matched) {
        const char *de_ip = stristr_(clean, "-de-iPhone");
        const char *de_pd = stristr_(clean, "-de-iPad");
        if (de_ip || de_pd) {
            const char *hit = de_ip ? de_ip : de_pd;
            char owner[64] = {0};
            size_t olen = (size_t)(hit - clean);
            if (olen >= sizeof(owner)) olen = sizeof(owner) - 1;
            memcpy(owner, clean, olen);
            owner[olen] = 0;
            char owner_fmt[64] = {0};
            format_suffix_tokens(owner, owner_fmt, sizeof(owner_fmt));
            _snprintf(out->display_name, sizeof(out->display_name), "%s 的 %s",
                      owner_fmt[0] ? owner_fmt : "用户", de_ip ? "iPhone" : "iPad");
        } else {
            format_suffix_tokens(clean, out->display_name, sizeof(out->display_name));
        }
    }

    classify_kind_icon(clean, out->display_name, out->kind, sizeof(out->kind),
                       out->icon, sizeof(out->icon));
}
