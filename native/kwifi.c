/*
 * kwifi.exe - native Windows shell for kwifi.
 *
 * One small program that:
 *   - embeds and runs the local HTTP backend (native/server.c)
 *   - opens the interface in an embedded WebView2 window
 *   - lives in the notification area (tray) with a right-click menu
 *   - configures zero-confirmation elevated autostart via Task Scheduler (\KwifiAutoStart)
 */

#define WIN32_LEAN_AND_MEAN
#ifndef _WIN32_WINNT
#define _WIN32_WINNT 0x0601
#endif
#ifndef UNICODE
#define UNICODE
#endif
#ifndef _UNICODE
#define _UNICODE
#endif

#include <winsock2.h>
#include <windows.h>
#include <shellapi.h>
#include <shlobj.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <wchar.h>
#include <math.h>
#include <stdarg.h>

#include "version.h"
#include "server.h"
#include "autostart.h"

#define APP_TITLE       L"kwifi"
#define TRAY_ID         1
#define WM_TRAYICON     (WM_APP + 1)
#define WM_APP_SHOW_UI  (WM_APP + 2)
#define WM_APP_HANDOVER (WM_APP + 3)
#define WM_APP_QUIT     (WM_APP + 4)
#define TIMER_ID        1

/* native/kgwebview.cpp - the interface window (WebView2, no browser) */
extern HWND kg_webview_open(HINSTANCE inst, const wchar_t *url,
                            const wchar_t *userDataDir, const wchar_t *dllPath);
extern BOOL kg_webview_alive(void);
extern BOOL kg_webview_failed(void);
extern long kg_webview_last_error(void);
extern void kg_webview_show(void);
extern void kg_webview_close(void);

static unsigned short g_port = 17899;
static HICON g_icon = NULL;
static BOOL g_uiWasOpen = FALSE;
static BOOL g_trayAdded = FALSE;
static UINT g_wmTaskbarCreated = 0;
static HWND g_hwnd = NULL;
static HANDLE g_instanceMutex = NULL;
static wchar_t g_root[MAX_PATH];
static wchar_t g_data[MAX_PATH];
static wchar_t g_exe[MAX_PATH];
static wchar_t g_asResult[MAX_PATH * 2];
static HINSTANCE g_inst = NULL;

static void mkdirs(wchar_t *path);
static HICON load_app_icon(int size);
static BOOL ensure_wv2_loader(wchar_t *out, size_t cch);
static void compute_data_dir(wchar_t *out, size_t cch);
static int dir_writable(const wchar_t *dir);

/* ---------------- log file (data\kwifi.log) ---------------- */

static void logf_(const char *fmt, ...)
{
    char path[MAX_PATH * 2];
    char line[1024];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(line, sizeof(line), fmt, ap);
    va_end(ap);

    if (g_data[0]) _snprintf(path, sizeof(path), "%ls\\kwifi.log", g_data);
    else _snprintf(path, sizeof(path), "%ls\\data\\kwifi.log", g_root);
    HANDLE h = CreateFileA(path, FILE_APPEND_DATA, FILE_SHARE_READ | FILE_SHARE_WRITE,
                           NULL, OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
    if (h == INVALID_HANDLE_VALUE) {
        char tmp[MAX_PATH] = {0};
        GetTempPathA(MAX_PATH, tmp);
        strcat(tmp, "kwifi.log");
        h = CreateFileA(tmp, FILE_APPEND_DATA, FILE_SHARE_READ | FILE_SHARE_WRITE,
                        NULL, OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
        if (h == INVALID_HANDLE_VALUE) return;
    }

    SYSTEMTIME st;
    GetLocalTime(&st);
    char stamp[64];
    _snprintf(stamp, sizeof(stamp), "[%04d-%02d-%02d %02d:%02d:%02d] ",
              st.wYear, st.wMonth, st.wDay, st.wHour, st.wMinute, st.wSecond);
    DWORD written = 0;
    WriteFile(h, stamp, (DWORD)strlen(stamp), &written, NULL);
    WriteFile(h, line, (DWORD)strlen(line), &written, NULL);
    WriteFile(h, "\r\n", 2, &written, NULL);
    CloseHandle(h);
}

/* ---------------- tiny HTTP client (plain sockets, loopback) ---------------- */

static BOOL http_call(const wchar_t *verb, const wchar_t *path, const char *body,
                      char *out, DWORD out_size)
{
    if (out && out_size) out[0] = 0;

    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa) != 0) return FALSE;

    SOCKET s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (s == INVALID_SOCKET) { WSACleanup(); return FALSE; }

    DWORD timeout = 3000;
    setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, (const char *)&timeout, sizeof(timeout));
    setsockopt(s, SOL_SOCKET, SO_SNDTIMEO, (const char *)&timeout, sizeof(timeout));

    struct sockaddr_in addr;
    ZeroMemory(&addr, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_port = htons(g_port);
    addr.sin_addr.s_addr = inet_addr("127.0.0.1");

    if (connect(s, (struct sockaddr *)&addr, sizeof(addr)) == SOCKET_ERROR) {
        closesocket(s);
        WSACleanup();
        return FALSE;
    }

    char verb_a[8] = {0};
    char path_a[160] = {0};
    wcstombs(verb_a, verb, sizeof(verb_a) - 1);
    wcstombs(path_a, path, sizeof(path_a) - 1);
    DWORD body_len = body ? (DWORD)strlen(body) : 0;

    char req[400];
    int n = snprintf(req, sizeof(req),
                     "%s %s HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n"
                     "Content-Type: application/json\r\nContent-Length: %lu\r\n\r\n",
                     verb_a, path_a, (unsigned long)body_len);
    if (n > 0) send(s, req, n, 0);
    if (body_len) send(s, body, (int)body_len, 0);

    char resp[1024];
    int total = 0;
    int r;
    while ((r = recv(s, resp + total, (int)sizeof(resp) - 1 - total, 0)) > 0) {
        total += r;
        if (total >= (int)sizeof(resp) - 1) break;
    }
    resp[total] = 0;

    closesocket(s);
    WSACleanup();

    BOOL ok = (strncmp(resp, "HTTP/1.1 2", 10) == 0) || (strncmp(resp, "HTTP/1.0 2", 10) == 0);
    logf_("%s %s -> %d bytes ok=%d", verb_a, path_a, total, ok);
    if (out && out_size) lstrcpynA(out, resp, (int)out_size);
    return ok;
}

static BOOL service_alive(void)
{
    return http_call(L"GET", L"/api/health", NULL, NULL, 0);
}

/* ---------------- backend bootstrap ---------------- */

static int g_serviceStarted = 0;

static BOOL start_service(void)
{
    if (g_serviceStarted) return TRUE;

    wchar_t dataDir[MAX_PATH * 2];
    if (g_data[0]) lstrcpynW(dataDir, g_data, MAX_PATH * 2);
    else compute_data_dir(dataDir, MAX_PATH * 2);

    int port = (int)g_port;
    wchar_t *penv = _wgetenv(L"KWIFI_PORT");
    if (penv && *penv) port = _wtoi(penv);

    srv_start(g_inst, g_root, dataDir, port);
    g_serviceStarted = 1;
    return TRUE;
}

/* ---------------- paths & directory helpers ---------------- */

static int dir_writable(const wchar_t *dir)
{
    wchar_t probe[MAX_PATH * 2];
    _snwprintf(probe, MAX_PATH * 2, L"%s\\.writable", dir);
    HANDLE h = CreateFileW(probe, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS,
                           FILE_ATTRIBUTE_TEMPORARY, NULL);
    if (h == INVALID_HANDLE_VALUE) return 0;
    CloseHandle(h);
    DeleteFileW(probe);
    return 1;
}

/* where the backend keeps its state (must match server.c) */
static void compute_data_dir(wchar_t *out, size_t cch)
{
    wchar_t *env = _wgetenv(L"KWIFI_DATA");
    if (env && *env) {
        lstrcpynW(out, env, (int)cch);
        return;
    }
    wchar_t appdata[MAX_PATH] = {0};
    if (GetEnvironmentVariableW(L"LOCALAPPDATA", appdata, MAX_PATH) == 0 || !appdata[0]) {
        if (GetEnvironmentVariableW(L"USERPROFILE", appdata, MAX_PATH) == 0) {
            lstrcpynW(appdata, L"C:\\", MAX_PATH);
        }
        lstrcatW(appdata, L"\\AppData\\Local");
    }
    _snwprintf(out, cch, L"%s\\Kwifi\\data", appdata);
}

static void mkdirs(wchar_t *path)
{
    if (SHCreateDirectoryExW(NULL, path, NULL) != ERROR_SUCCESS) {
        CreateDirectoryW(path, NULL);
    }
}

/* ---------------- autostart CLI helper ---------------- */

static const char *method_name(autostart_method_t m)
{
    switch (m) {
    case AS_METHOD_TASK:           return "task";
    case AS_METHOD_LEGACY_RUN:     return "legacy_run";
    case AS_METHOD_LEGACY_STARTUP: return "legacy_startup";
    default:                       return "none";
    }
}

static void write_autostart_report(int ok, const wchar_t *error, const autostart_info_t *info)
{
    if (!g_asResult[0]) return;
    mkdirs(g_asResult);

    wchar_t path[MAX_PATH * 2];
    _snwprintf(path, MAX_PATH * 2, L"%s\\autostart.txt", g_asResult);
    HANDLE h = CreateFileW(path, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS,
                           FILE_ATTRIBUTE_NORMAL, NULL);
    if (h == INVALID_HANDLE_VALUE) return;

    char cmd[1024] = {0}, er[512] = {0};
    WideCharToMultiByte(CP_UTF8, 0, info && info->command[0] ? info->command : L"", -1,
                        cmd, sizeof(cmd), NULL, NULL);
    WideCharToMultiByte(CP_UTF8, 0, error ? error : L"", -1,
                        er, sizeof(er), NULL, NULL);

    char buf[2048];
    int n = _snprintf(buf, sizeof(buf),
                      "ok=%d\nenabled=%d\nmethod=%s\npathMatch=%d\nlegacyFound=%d\n"
                      "accessDenied=%d\ncommand=%s\nerror=%s\nelevated=%d\n",
                      ok,
                      info ? info->enabled : 0,
                      info ? method_name(info->method) : "none",
                      info ? info->path_match : 0,
                      info ? info->legacy_found : 0,
                      info ? info->access_denied : 0,
                      cmd, er, autostart_is_elevated());
    DWORD written = 0;
    WriteFile(h, buf, (DWORD)n, &written, NULL);
    CloseHandle(h);
}

static int do_autostart_cli(const wchar_t *mode, const wchar_t *sid)
{
    autostart_info_t info;
    ZeroMemory(&info, sizeof(info));

    if (_wcsicmp(mode, L"status") == 0) {
        autostart_query(&info);
        write_autostart_report(1, L"", &info);
        return 0;
    }

    int enable = (_wcsicmp(mode, L"on") == 0) ? 1 : 0;
    wchar_t err[512] = {0};
    int rc = autostart_is_elevated()
                 ? autostart_apply_elevated(enable, sid, err, 512)
                 : autostart_set(enable, &info, err, 512);
    autostart_query(&info);
    write_autostart_report(rc == 0 ? 1 : 0, err, &info);
    return rc;
}

/* ---------------- interface window ---------------- */

static void open_ui(void)
{
    if (kg_webview_alive()) {
        kg_webview_show();
        logf_("open_ui: existing window raised");
        return;
    }

    wchar_t url[128];
    _snwprintf(url, 128, L"http://127.0.0.1:%u/", (unsigned)g_port);

    wchar_t profile[MAX_PATH * 2];
    _snwprintf(profile, MAX_PATH * 2, L"%s\\webview", g_data);
    mkdirs(profile);
    if (GetFileAttributesW(profile) == INVALID_FILE_ATTRIBUTES) {
        wchar_t appdata[MAX_PATH] = {0};
        if (GetEnvironmentVariableW(L"LOCALAPPDATA", appdata, MAX_PATH) > 0 && appdata[0]) {
            _snwprintf(profile, MAX_PATH * 2, L"%s\\Kwifi\\webview", appdata);
            mkdirs(profile);
        }
    }
    logf_("open_ui: profile %ls", profile);

    wchar_t loader[MAX_PATH * 2];
    if (!ensure_wv2_loader(loader, MAX_PATH * 2)) {
        logf_("open_ui: webview loader unavailable in %ls", g_data);
        MessageBoxW(NULL,
                    L"无法解出 WebView2Loader.dll（界面组件）。\n\n"
                    L"可能是数据目录不可写，或被杀毒软件拦截。",
                    APP_TITLE, MB_ICONERROR | MB_OK);
        return;
    }

    logf_("open_ui: creating webview window");
    HWND ui = kg_webview_open(g_inst, url, profile, loader);

    for (int i = 0; i < 80 && !kg_webview_alive() && !kg_webview_failed(); i++) Sleep(100);

    if (!kg_webview_alive() && !kg_webview_failed()) {
        wchar_t msg[1024];
        _snwprintf(msg, 1024,
                   L"WebView2 在 8 秒内没有初始化完成。\n\n"
                   L"请确认已安装 Microsoft Edge WebView2 Runtime（Windows 11 自带）。\n"
                   L"若反复出现，删除下面的目录后重启程序：\n%ls\n",
                   profile);
        MessageBoxW(NULL, msg, APP_TITLE, MB_ICONERROR | MB_OK);
        logf_("open_ui: webview did not initialise in 8s");
        return;
    }

    if (kg_webview_failed()) {
        logf_("open_ui: webview failed (0x%08lX), retrying with a fresh profile",
              (unsigned long)kg_webview_last_error());
        kg_webview_close();

        wchar_t fresh[MAX_PATH * 2];
        _snwprintf(fresh, MAX_PATH * 2, L"%s-%lu", profile, (unsigned long)GetCurrentProcessId());
        mkdirs(fresh);
        ui = kg_webview_open(g_inst, url, fresh, loader);
        for (int i = 0; i < 25 && !kg_webview_alive() && !kg_webview_failed(); i++) Sleep(100);
    }

    if (kg_webview_failed()) {
        wchar_t msg[1024];
        _snwprintf(msg, 1024,
                   L"界面组件启动失败（0x%08lX）。\n\n"
                   L"服务本身已经运行，可以稍后重试。\n"
                   L"若反复失败，请删除下面的目录后重启程序：\n%ls\n",
                   (unsigned long)kg_webview_last_error(), profile);
        MessageBoxW(NULL, msg, APP_TITLE, MB_ICONERROR | MB_OK);
        return;
    }

    if (ui) {
        HICON big = load_app_icon(32);
        HICON small = load_app_icon(16);
        if (big) SendMessageW(ui, WM_SETICON, ICON_BIG, (LPARAM)big);
        if (small) SendMessageW(ui, WM_SETICON, ICON_SMALL, (LPARAM)small);
    }
}

static BOOL ui_window_exists(void)
{
    return kg_webview_alive() ? TRUE : FALSE;
}

static void close_ui(void)
{
    if (kg_webview_alive()) kg_webview_close();
}

/* ---------------- tray icon ---------------- */

static HICON make_icon(int size)
{
    BITMAPV5HEADER bi;
    ZeroMemory(&bi, sizeof(bi));
    bi.bV5Size = sizeof(bi);
    bi.bV5Width = size;
    bi.bV5Height = -size;
    bi.bV5Planes = 1;
    bi.bV5BitCount = 32;
    bi.bV5Compression = BI_BITFIELDS;
    bi.bV5RedMask = 0x00FF0000;
    bi.bV5GreenMask = 0x0000FF00;
    bi.bV5BlueMask = 0x000000FF;
    bi.bV5AlphaMask = 0xFF000000;

    HDC screen = GetDC(NULL);
    void *bits = NULL;
    HBITMAP color = CreateDIBSection(screen, (BITMAPINFO *)&bi, DIB_RGB_COLORS, &bits, NULL, 0);
    ReleaseDC(NULL, screen);
    if (!color || !bits) return LoadIconW(NULL, IDI_APPLICATION);

    unsigned char *px = (unsigned char *)bits;
    double c = (size - 1) / 2.0;
    double outer = size * 0.48;
    for (int y = 0; y < size; y++) {
        for (int x = 0; x < size; x++) {
            unsigned char *p = px + ((size_t)y * size + x) * 4;
            double d = sqrt((x - c) * (x - c) + (y - c) * (y - c));
            int alpha = 0;
            if (d <= outer - 1.0) alpha = 255;
            else if (d <= outer) alpha = (int)((outer - d) * 255);

            double t = (double)(x + y) / (2.0 * (size - 1));
            int r = (int)(91 + (160 - 91) * t);
            int g = (int)(140 + (107 - 140) * t);
            int b = 255;
            if (d <= size * 0.18) { r = 255; g = 255; b = 255; }

            p[0] = (unsigned char)b;
            p[1] = (unsigned char)g;
            p[2] = (unsigned char)r;
            p[3] = (unsigned char)alpha;
        }
    }

    HBITMAP mask = CreateBitmap(size, size, 1, 1, NULL);
    ICONINFO ii;
    ZeroMemory(&ii, sizeof(ii));
    ii.fIcon = TRUE;
    ii.hbmMask = mask;
    ii.hbmColor = color;

    HICON icon = CreateIconIndirect(&ii);
    DeleteObject(color);
    DeleteObject(mask);
    return icon ? icon : LoadIconW(NULL, IDI_APPLICATION);
}

static HICON load_app_icon(int size)
{
    HINSTANCE mod = GetModuleHandleW(NULL);
    HICON h = (HICON)LoadImageW(mod, MAKEINTRESOURCEW(1), IMAGE_ICON,
                                size, size, LR_DEFAULTCOLOR | LR_SHARED);
    if (!h) h = (HICON)LoadImageW(mod, MAKEINTRESOURCEW(1), IMAGE_ICON,
                                  0, 0, LR_DEFAULTCOLOR | LR_SHARED | LR_DEFAULTSIZE);
    if (!h) h = make_icon(size);
    return h;
}

static void add_tray(HWND hwnd)
{
    NOTIFYICONDATAW nid;
    ZeroMemory(&nid, sizeof(nid));
    nid.cbSize = sizeof(nid);
    nid.hWnd = hwnd;
    nid.uID = TRAY_ID;
    nid.uFlags = NIF_ICON | NIF_MESSAGE | NIF_TIP;
    nid.uCallbackMessage = WM_TRAYICON;
    nid.hIcon = g_icon;
    lstrcpynW(nid.szTip, APP_TITLE, 64);
    if (Shell_NotifyIconW(NIM_ADD, &nid)) {
        g_trayAdded = TRUE;
        logf_("tray: icon added");
    } else {
        logf_("tray: Shell_NotifyIcon failed (%lu)", (unsigned long)GetLastError());
    }
}

static void balloon(HWND hwnd, const wchar_t *title, const wchar_t *text)
{
    if (!g_trayAdded) return;
    NOTIFYICONDATAW nid;
    ZeroMemory(&nid, sizeof(nid));
    nid.cbSize = sizeof(nid);
    nid.hWnd = hwnd;
    nid.uID = TRAY_ID;
    nid.uFlags = NIF_INFO;
    nid.dwInfoFlags = NIIF_INFO;
    lstrcpynW(nid.szInfoTitle, title, 64);
    lstrcpynW(nid.szInfo, text, 256);
    Shell_NotifyIconW(NIM_MODIFY, &nid);
}

/* ---------------- menu ---------------- */

static void show_menu(HWND hwnd)
{
    POINT pt;
    GetCursorPos(&pt);

    HMENU menu = CreatePopupMenu();
    AppendMenuW(menu, MF_STRING, 1, L"打开界面");
    AppendMenuW(menu, MF_SEPARATOR, 0, NULL);
    AppendMenuW(menu, MF_STRING, 2, L"重启热点");
    AppendMenuW(menu, MF_STRING, 3, L"停止热点");
    AppendMenuW(menu, MF_SEPARATOR, 0, NULL);
    AppendMenuW(menu, MF_STRING, 4, L"打开日志目录");
    AppendMenuW(menu, MF_SEPARATOR, 0, NULL);
    AppendMenuW(menu, MF_STRING, 5, L"退出");

    SetForegroundWindow(hwnd);
    TrackPopupMenu(menu, TPM_RIGHTBUTTON, pt.x, pt.y, 0, hwnd, NULL);
    DestroyMenu(menu);
}

static void do_command(HWND hwnd, int id)
{
    switch (id) {
    case 1:
        open_ui();
        break;
    case 2:
        balloon(hwnd, APP_TITLE, L"正在重启热点…");
        http_call(L"POST", L"/api/hotspot/restart", "{}", NULL, 0);
        break;
    case 3:
        http_call(L"POST", L"/api/hotspot", "{\"action\":\"stop\"}", NULL, 0);
        balloon(hwnd, APP_TITLE, L"热点已停止");
        break;
    case 4: {
        wchar_t dir[MAX_PATH];
        if (g_data[0]) lstrcpynW(dir, g_data, MAX_PATH);
        else _snwprintf(dir, MAX_PATH, L"%s\\data", g_root);
        ShellExecuteW(NULL, L"open", dir, NULL, NULL, SW_SHOWNORMAL);
        break;
    }
    case 5:
        close_ui();
        http_call(L"POST", L"/api/quit", "{\"stopHotspot\":true}", NULL, 0);
        srv_stop();
        DestroyWindow(hwnd);
        break;
    }
}

/* ---------------- window procedure ---------------- */

static LRESULT CALLBACK WndProc(HWND hwnd, UINT msg, WPARAM wParam, LPARAM lParam)
{
    if (g_wmTaskbarCreated && msg == g_wmTaskbarCreated) {
        g_trayAdded = FALSE;
        add_tray(hwnd);
        return 0;
    }

    switch (msg) {
    case WM_TRAYICON:
        if (LOWORD(lParam) == WM_RBUTTONUP || LOWORD(lParam) == WM_CONTEXTMENU) show_menu(hwnd);
        else if (LOWORD(lParam) == WM_LBUTTONDBLCLK) open_ui();
        return 0;

    case WM_COMMAND:
        do_command(hwnd, LOWORD(wParam));
        return 0;

    case WM_APP_SHOW_UI:
        open_ui();
        return 0;

    case WM_APP_HANDOVER:
        close_ui();
        srv_stop();
        if (g_instanceMutex) {
            ReleaseMutex(g_instanceMutex);
            CloseHandle(g_instanceMutex);
            g_instanceMutex = NULL;
        }
        DestroyWindow(hwnd);
        return 0;

    case WM_APP_QUIT:
        close_ui();
        srv_stop();
        DestroyWindow(hwnd);
        return 0;

    case WM_TIMER:
        if (wParam == TIMER_ID) {
            if (!g_trayAdded) add_tray(hwnd);

            wchar_t quitFile[MAX_PATH * 2];
            if (g_data[0]) _snwprintf(quitFile, MAX_PATH * 2, L"%s\\.quit", g_data);
            else _snwprintf(quitFile, MAX_PATH * 2, L"%s\\data\\.quit", g_root);
            if (GetFileAttributesW(quitFile) != INVALID_FILE_ATTRIBUTES) {
                DeleteFileW(quitFile);
                close_ui();
                DestroyWindow(hwnd);
                return 0;
            }

            BOOL open = ui_window_exists();
            if (g_uiWasOpen && !open) {
                balloon(hwnd, APP_TITLE,
                        L"界面已关闭，热点仍在右下角运行。右键图标可打开界面或退出。");
            }
            g_uiWasOpen = open;
        }
        return 0;

    case WM_DESTROY:
        PostQuitMessage(0);
        return 0;
    }
    return DefWindowProcW(hwnd, msg, wParam, lParam);
}

/* ---------------- single instance & version check ---------------- */

/* Returns:
 *   0 = same version or no health response
 *   1 = older/different version running, user agreed to shut it down and take over
 *   2 = older/different version running, user declined
 */
static int warn_version_mismatch(void)
{
    char body[1024] = {0};
    if (!http_call(L"GET", L"/api/health", NULL, body, sizeof(body))) return 0;

    char *p = strstr(body, "\"app\":\"");
    if (!p) return 0;
    p += 7;
    char running[64] = {0};
    int i = 0;
    while (*p && *p != '"' && i < 63) running[i++] = *p++;

    if (_stricmp(running, APP_VERSION) == 0) return 0;

    wchar_t wrunning[64] = {0};
    wchar_t mine[64] = {0};
    MultiByteToWideChar(CP_UTF8, 0, running[0] ? running : "unknown", -1, wrunning, 64);
    MultiByteToWideChar(CP_UTF8, 0, APP_VERSION, -1, mine, 64);

    wchar_t msg[1024];
    _snwprintf(msg, 1024,
               L"检测到后台正在运行另一版本（%ls），当前启动的是 %ls。\n\n"
               L"是否立即关闭后台旧版本并切换到新版本？\n"
               L"（切换期间不会主动断开热点，可随时在新界面继续管理）",
               wrunning, mine);
    int ans = MessageBoxW(NULL, msg, APP_TITLE, MB_ICONWARNING | MB_YESNO | MB_DEFBUTTON1);
    if (ans == IDYES) {
        http_call(L"POST", L"/api/quit", "{\"stopHotspot\":false}", NULL, 0);
        return 1;
    }
    return 2;
}

static void mutex_name(wchar_t *out, size_t cch)
{
    if (g_port == 17899) lstrcpynW(out, L"Local\\KwifiShell", (int)cch);
    else _snwprintf(out, cch, L"Local\\KwifiShell-%u", (unsigned)g_port);
}

static BOOL already_running(BOOL tray_only, BOOL takeover)
{
    wchar_t mname[64];
    mutex_name(mname, 64);

    int attempts = takeover ? 50 : 1;
    BOOL promptedMismatch = FALSE;
    for (int i = 0; i < attempts; i++) {
        HANDLE mutex = CreateMutexW(NULL, TRUE, mname);
        DWORD err = GetLastError();

        if (mutex && err != ERROR_ALREADY_EXISTS) {
            g_instanceMutex = mutex;
            return FALSE;
        }
        if (mutex) CloseHandle(mutex);

        if (!tray_only && !promptedMismatch) {
            promptedMismatch = TRUE;
            int mm = warn_version_mismatch();
            if (mm == 1) {
                /* Wait up to 5s for the old instance to release the mutex and exit */
                attempts = i + 50;
                Sleep(100);
                continue;
            }
            if (mm == 2) {
                return TRUE;
            }
        }

        if (takeover && i + 1 < attempts) {
            Sleep(100);
            continue;
        }
        if (attempts > 1 && i + 1 < attempts) {
            Sleep(100);
            continue;
        }

        /* Same version already running: ask it to show UI */
        if (!tray_only) {
            if (!http_call(L"POST", L"/api/ui/show", "{}", NULL, 0)) {
                HWND existing = FindWindowW(L"KwifiTrayWnd", NULL);
                if (existing) PostMessageW(existing, WM_APP_SHOW_UI, 0, 0);
            }
        }
        return TRUE;
    }
    if (!tray_only) {
        MessageBoxW(NULL,
                    L"旧版本未能及时退出（可能是以管理员权限在后台运行）。\n\n"
                    L"请在右下角托盘右键「退出」，或以管理员身份运行本程序后重试。",
                    APP_TITLE, MB_ICONWARNING | MB_OK);
    }
    return TRUE;
}

/* ---------------- WebView2 loader extraction ---------------- */

static BOOL ensure_wv2_loader(wchar_t *out, size_t cch)
{
    wchar_t candidate[3][MAX_PATH * 2];
    int n = 0;

    _snwprintf(candidate[n++], MAX_PATH * 2, L"%s\\WebView2Loader.dll", g_root);
    if (g_data[0]) _snwprintf(candidate[n++], MAX_PATH * 2, L"%s\\WebView2Loader.dll", g_data);
    {
        wchar_t tmp[MAX_PATH] = {0};
        GetTempPathW(MAX_PATH, tmp);
        _snwprintf(candidate[n++], MAX_PATH * 2, L"%sKwifi-webview\\WebView2Loader.dll", tmp);
    }

    for (int i = 0; i < n; i++) {
        WIN32_FILE_ATTRIBUTE_DATA info;
        if (GetFileAttributesExW(candidate[i], GetFileExInfoStandard, &info) &&
            info.nFileSizeLow == srv_wv2_loader_size()) {
            lstrcpynW(out, candidate[i], (int)cch);
            return TRUE;
        }

        wchar_t dir[MAX_PATH * 2];
        lstrcpynW(dir, candidate[i], MAX_PATH * 2);
        wchar_t *slash = wcsrchr(dir, L'\\');
        if (slash) { *slash = 0; mkdirs(dir); }

        if (srv_write_wv2_loader(candidate[i]) &&
            GetFileAttributesExW(candidate[i], GetFileExInfoStandard, &info) &&
            info.nFileSizeLow == srv_wv2_loader_size()) {
            lstrcpynW(out, candidate[i], (int)cch);
            logf_("loader: using %ls", candidate[i]);
            return TRUE;
        }
        logf_("webview loader write failed: %ls (err %lu)", candidate[i],
              (unsigned long)GetLastError());
    }
    return FALSE;
}

/* ---------------- self-test ---------------- */

static int run_selftest(void)
{
    wchar_t report[8192];
    int n = 0;
    wchar_t probe[MAX_PATH * 2];

    n += _snwprintf(report + n, 8192 - n,
                    L"kwifi self test\n"
                    L"================\n"
                    L"version  : %hs\n"
                    L"exe      : %ls\n"
                    L"elevated : %ls\n"
                    L"data dir : %ls\n",
                    APP_VERSION, g_exe,
                    autostart_is_elevated() ? L"yes" : L"NO (not administrator)",
                    g_data);

    _snwprintf(probe, MAX_PATH * 2, L"%s\\.selftest", g_data);
    HANDLE h = CreateFileW(probe, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS,
                           FILE_ATTRIBUTE_TEMPORARY, NULL);
    int writable = (h != INVALID_HANDLE_VALUE);
    if (writable) { CloseHandle(h); DeleteFileW(probe); }
    n += _snwprintf(report + n, 8192 - n, L"writable : %ls\n",
                    writable ? L"yes" : L"NO - settings cannot be saved");

    wchar_t loader[MAX_PATH * 2];
    int haveLoader = ensure_wv2_loader(loader, MAX_PATH * 2);
    n += _snwprintf(report + n, 8192 - n, L"loader   : %ls\n",
                    haveLoader ? loader : L"MISSING");

    {
        wchar_t ver[128] = {0};
        DWORD cb = sizeof(ver);
        const wchar_t *key =
            L"SOFTWARE\\WOW6432Node\\Microsoft\\EdgeUpdate\\Clients\\"
            L"{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}";
        LONG rc = RegGetValueW(HKEY_LOCAL_MACHINE, key, L"pv", RRF_RT_REG_SZ,
                               NULL, ver, &cb);
        if (rc != ERROR_SUCCESS) {
            cb = sizeof(ver);
            rc = RegGetValueW(HKEY_CURRENT_USER,
                              L"SOFTWARE\\Microsoft\\EdgeUpdate\\Clients\\"
                              L"{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}",
                              L"pv", RRF_RT_REG_SZ, NULL, ver, &cb);
        }
        n += _snwprintf(report + n, 8192 - n, L"webview2 : %ls\n",
                        rc == ERROR_SUCCESS ? ver : L"NOT INSTALLED");
    }

    autostart_info_t as;
    autostart_query(&as);
    n += _snwprintf(report + n, 8192 - n,
                    L"autostart: enabled=%d method=%hs pathMatch=%d legacy=%d\n",
                    as.enabled, method_name(as.method), as.path_match, as.legacy_found);

    {
        wchar_t xml[8192];
        int xmlOk = autostart_build_task_xml(L"S-1-5-21-0-0-0-1000", g_exe, g_root, xml, 8192) &&
                    wcsstr(xml, L"<ExecutionTimeLimit>PT0S</ExecutionTimeLimit>") != NULL &&
                    wcsstr(xml, L"<DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>") != NULL &&
                    wcsstr(xml, L"<RunLevel>HighestAvailable</RunLevel>") != NULL;
        n += _snwprintf(report + n, 8192 - n, L"task xml : %ls\n",
                        xmlOk ? L"valid" : L"INVALID");
    }

    wchar_t mname[64];
    mutex_name(mname, 64);
    HANDLE m = CreateMutexW(NULL, FALSE, mname);
    DWORD merr = GetLastError();
    int running = (m && merr == ERROR_ALREADY_EXISTS) || (!m && merr == ERROR_ACCESS_DENIED);
    if (m) CloseHandle(m);
    n += _snwprintf(report + n, 8192 - n, L"instance : %ls\n",
                    running ? L"already running" : L"none");

    WSADATA wsa;
    int portOk = 0;
    if (WSAStartup(MAKEWORD(2, 2), &wsa) == 0) {
        SOCKET s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
        if (s != INVALID_SOCKET) {
            BOOL yes = TRUE;
            setsockopt(s, SOL_SOCKET, SO_REUSEADDR, (const char *)&yes, sizeof(yes));
            struct sockaddr_in a;
            ZeroMemory(&a, sizeof(a));
            a.sin_family = AF_INET;
            a.sin_port = htons(g_port);
            a.sin_addr.s_addr = inet_addr("127.0.0.1");
            portOk = bind(s, (struct sockaddr *)&a, sizeof(a)) == 0;
            closesocket(s);
        }
        WSACleanup();
    }
    n += _snwprintf(report + n, 8192 - n, L"port %u   : %ls\n", (unsigned)g_port,
                    portOk ? L"free" : L"IN USE");
    n += _snwprintf(report + n, 8192 - n, L"\nbackend answers: %ls\n",
                    service_alive() ? L"yes" : L"no");

    _snwprintf(probe, MAX_PATH * 2, L"%s\\selftest.txt", g_data);
    HANDLE out = CreateFileW(probe, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS,
                             FILE_ATTRIBUTE_NORMAL, NULL);
    if (out != INVALID_HANDLE_VALUE) {
        DWORD w = 0;
        char utf8[8192];
        int len = WideCharToMultiByte(CP_UTF8, 0, report, -1, utf8, sizeof(utf8), NULL, NULL);
        WriteFile(out, utf8, (DWORD)(len > 0 ? len - 1 : 0), &w, NULL);
        CloseHandle(out);
    }

    if (!wcsstr(GetCommandLineW(), L"--quiet")) {
        MessageBoxW(NULL, report, L"kwifi - self test", MB_ICONINFORMATION | MB_OK);
    }
    return 0;
}

/* ---------------- entry point ---------------- */

static void parse_flag_value(const wchar_t *cmdline, const wchar_t *flag,
                             wchar_t *out, size_t cch)
{
    if (!out || cch == 0) return;
    out[0] = 0;
    const wchar_t *p = wcsstr(cmdline, flag);
    if (!p) return;
    p += wcslen(flag);
    while (*p == L' ') p++;
    BOOL quoted = (*p == L'"');
    if (quoted) p++;
    size_t i = 0;
    while (*p && i + 1 < cch) {
        if (quoted) {
            if (*p == L'"') break;
        } else {
            if (*p == L' ' || *p == L'\t') break;
        }
        out[i++] = *p++;
    }
    out[i] = 0;
}

int WINAPI wWinMain(HINSTANCE inst, HINSTANCE prev, PWSTR cmdline, int show)
{
    (void)prev;
    (void)show;
    g_inst = inst;

    wchar_t exe_path[MAX_PATH];
    GetModuleFileNameW(NULL, exe_path, MAX_PATH);
    lstrcpynW(g_exe, exe_path, MAX_PATH);

    BOOL tray_only = wcsstr(cmdline, L"--tray") != NULL;
    BOOL takeover = wcsstr(cmdline, L"--takeover") != NULL;
    BOOL explicit_runas = wcsstr(cmdline, L"--runas") != NULL;

    {
        wchar_t *penv = _wgetenv(L"KWIFI_PORT");
        if (penv && *penv) g_port = (unsigned short)_wtoi(penv);
    }

    lstrcpynW(g_root, exe_path, MAX_PATH);
    {
        wchar_t *slash = wcsrchr(g_root, L'\\');
        if (slash) *slash = 0;
    }

    {
        wchar_t data_dir[MAX_PATH * 2];
        compute_data_dir(data_dir, MAX_PATH * 2);
        mkdirs(data_dir);

        if (!dir_writable(data_dir)) {
            wchar_t beside[MAX_PATH * 2];
            _snwprintf(beside, MAX_PATH * 2, L"%s\\data", g_root);
            mkdirs(beside);
            if (dir_writable(beside)) {
                lstrcpynW(data_dir, beside, MAX_PATH * 2);
            } else {
                wchar_t tmp[MAX_PATH] = {0};
                GetTempPathW(MAX_PATH, tmp);
                _snwprintf(data_dir, MAX_PATH * 2, L"%sKwifi-data", tmp);
                mkdirs(data_dir);
            }
        }
        lstrcpynW(g_data, data_dir, MAX_PATH);
    }

    autostart_init(g_exe, g_root);

    /* one-shot CLI operations */
    if (wcsstr(cmdline, L"--autostart")) {
        wchar_t mode[16] = {0}, sid[128] = {0};
        parse_flag_value(cmdline, L"--autostart", mode, 16);
        parse_flag_value(cmdline, L"--sid", sid, 128);
        parse_flag_value(cmdline, L"--result", g_asResult, MAX_PATH * 2);
        return do_autostart_cli(mode[0] ? mode : L"status", sid);
    }

    if (wcsstr(cmdline, L"--selftest")) {
        return run_selftest();
    }

    if (wcsstr(cmdline, L"--probe")) {
        return start_service() ? 0 : 1;
    }

    /* single instance check BEFORE any elevation prompt */
    if (already_running(tray_only, takeover)) return 0;

    /* only explicit --runas elevates at launch; --tray never prompts UAC */
    if (!autostart_is_elevated() && explicit_runas && !wcsstr(cmdline, L"--elevated")) {
        wchar_t args[MAX_PATH * 2];
        _snwprintf(args, MAX_PATH * 2, L"--elevated %s", cmdline ? cmdline : L"");
        HINSTANCE hr = ShellExecuteW(NULL, L"runas", exe_path, args, NULL, SW_SHOWNORMAL);
        if ((INT_PTR)hr > 32) {
            if (g_instanceMutex) {
                ReleaseMutex(g_instanceMutex);
                CloseHandle(g_instanceMutex);
                g_instanceMutex = NULL;
            }
            return 0;
        }
        logf_("elevation declined (%p)", (void *)(INT_PTR)hr);
    }

    logf_("boot: %ls data=%ls elevated=%d tray=%d",
          g_root, g_data, autostart_is_elevated(), tray_only ? 1 : 0);

    g_wmTaskbarCreated = RegisterWindowMessageW(L"TaskbarCreated");
    g_icon = load_app_icon(16);

    WNDCLASSEXW wc;
    ZeroMemory(&wc, sizeof(wc));
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = WndProc;
    wc.hInstance = inst;
    wc.lpszClassName = L"KwifiTrayWnd";
    wc.hIcon = load_app_icon(32);
    wc.hIconSm = load_app_icon(16);
    RegisterClassExW(&wc);

    g_hwnd = CreateWindowExW(0, wc.lpszClassName, L"kwifi", WS_POPUP,
                             0, 0, 0, 0, NULL, NULL, inst, NULL);
    if (!g_hwnd) return 1;

    /* Allow an unelevated second launch to ask an elevated tray owner to show UI */
    ChangeWindowMessageFilterEx(g_hwnd, WM_APP_SHOW_UI, MSGFLT_ALLOW, NULL);

    add_tray(g_hwnd);
    SetTimer(g_hwnd, TIMER_ID, 2000, NULL);

    BOOL backendReady = start_service();
    if (!backendReady) {
        balloon(g_hwnd, APP_TITLE, L"本地服务启动失败，请查看 data\\server.log");
    } else if (!tray_only) {
        open_ui();
    } else {
        logf_("tray only: interface not opened");
    }
    g_uiWasOpen = ui_window_exists();

    MSG msg;
    while (GetMessageW(&msg, NULL, 0, 0)) {
        TranslateMessage(&msg);
        DispatchMessageW(&msg);
    }

    close_ui();
    srv_stop();

    NOTIFYICONDATAW nid;
    ZeroMemory(&nid, sizeof(nid));
    nid.cbSize = sizeof(nid);
    nid.hWnd = g_hwnd;
    nid.uID = TRAY_ID;
    Shell_NotifyIconW(NIM_DELETE, &nid);
    if (g_icon) DestroyIcon(g_icon);
    if (g_instanceMutex) {
        ReleaseMutex(g_instanceMutex);
        CloseHandle(g_instanceMutex);
        g_instanceMutex = NULL;
    }
    return 0;
}

/* ---------------- exposed to the backend ---------------- */

void kwifi_autostart_query(autostart_info_t *info)
{
    autostart_query(info);
}

int kwifi_autostart_set(int enable, autostart_info_t *info, wchar_t *err, int err_cch)
{
    return autostart_set(enable, info, err, err_cch);
}

void kwifi_request_show_ui(void)
{
    if (g_hwnd) PostMessageW(g_hwnd, WM_APP_SHOW_UI, 0, 0);
}

void kwifi_request_exit(void)
{
    if (g_hwnd) PostMessageW(g_hwnd, WM_APP_QUIT, 0, 0);
}

int kwifi_is_admin(void)
{
    return autostart_is_elevated();
}

void kwifi_request_elevation(void)
{
    HINSTANCE hr = ShellExecuteW(NULL, L"runas", g_exe, L"--elevated --takeover",
                                 NULL, SW_SHOWNORMAL);
    if ((INT_PTR)hr <= 32) {
        logf_("elevation declined (%p)", (void *)(INT_PTR)hr);
        return;
    }
    logf_("elevation granted, handing over");
    if (g_hwnd) PostMessageW(g_hwnd, WM_APP_HANDOVER, 0, 0);
}
