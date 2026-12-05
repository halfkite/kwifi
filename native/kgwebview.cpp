/*
 * kgwebview.cpp - the interface window of kwifi.
 *
 * The UI is a web page, but it must not be shown in a browser: this host owns a
 * normal Win32 window and renders the page with the WebView2 control that ships
 * with Edge. Closing the window releases WebView2 to keep idle tray memory low,
 * and reopening recreates it on demand.
 *
 * WebView2Loader.dll is loaded dynamically, so the build needs no MSVC import
 * library and the program can report a clear error when the runtime is absent.
 */

#define WIN32_LEAN_AND_MEAN
#define UNICODE
#define _UNICODE
#include <windows.h>
#include <objbase.h>
#include <stdio.h>
#include <string>
#include "WebView2.h"

/* MinGW has no MSVC-style __uuidof for MIDL interfaces, so declare them here */
__CRT_UUID_DECL(ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler,
                0x4e8a3389, 0xc9d8, 0x4bd2, 0xb6, 0xb5, 0x12, 0x4f, 0xee, 0x6c, 0xc1, 0x4d)
__CRT_UUID_DECL(ICoreWebView2CreateCoreWebView2ControllerCompletedHandler,
                0x6c4819f3, 0xc9b7, 0x4260, 0x81, 0x27, 0xc9, 0xf5, 0xbd, 0xe7, 0xf6, 0x8c)

typedef HRESULT(STDAPICALLTYPE *CreateEnvFn)(
    PCWSTR browserExecutableFolder,
    PCWSTR userDataFolder,
    ICoreWebView2EnvironmentOptions *options,
    ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler *handler);

static HWND g_hwnd = NULL;
static ICoreWebView2Controller *g_controller = NULL;
static ICoreWebView2 *g_webview = NULL;
static std::wstring g_url;
static std::wstring g_userData;
static std::wstring g_dllPath;
static std::wstring g_statusMsg;
static HBRUSH g_bgBrush = NULL;
static bool g_ready = false;
static bool g_failed = false;
static bool g_retriedFresh = false;
static HRESULT g_lastError = S_OK;

static void resize_webview(void)
{
    if (!g_controller || !g_hwnd) return;
    RECT rc;
    GetClientRect(g_hwnd, &rc);
    g_controller->put_Bounds(rc);
}

static void set_status_text(const std::wstring &msg)
{
    g_statusMsg = msg;
    if (g_hwnd && IsWindow(g_hwnd)) {
        InvalidateRect(g_hwnd, NULL, TRUE);
    }
}

static bool init_webview(const wchar_t *dllPath, const wchar_t *userDataDir);

static bool retry_with_fresh_profile(HRESULT err)
{
    if (g_retriedFresh || !g_hwnd || !IsWindow(g_hwnd) || g_dllPath.empty()) {
        return false;
    }
    g_retriedFresh = true;

    wchar_t tmp[MAX_PATH] = {0};
    GetTempPathW(MAX_PATH, tmp);
    wchar_t fresh[MAX_PATH * 2];
    _snwprintf(fresh, MAX_PATH * 2, L"%sKwifi-wv2-%lu-%lu",
               tmp, (unsigned long)GetCurrentProcessId(), (unsigned long)GetTickCount());
    CreateDirectoryW(fresh, NULL);

    wchar_t msg[256];
    _snwprintf(msg, 256, L"正在重置界面缓存重试 (0x%08lX)…", (unsigned long)err);
    set_status_text(msg);

    return init_webview(g_dllPath.c_str(), fresh);
}

static void handle_async_failure(HRESULT result)
{
    if (retry_with_fresh_profile(result)) return;

    g_failed = true;
    g_lastError = result;
    wchar_t msg[512];
    _snwprintf(msg, 512,
               L"界面组件 WebView2 初始化失败 (0x%08lX)。\n\n"
               L"本地服务 %ls 仍在运行，可在浏览器中访问该地址，\n"
               L"或关闭后删除界面缓存目录再重试。",
               (unsigned long)result, g_url.c_str());
    set_status_text(msg);
}

/* ---------------- COM helpers (no WRL under MinGW) ---------------- */

template <class I>
class Handler : public I
{
public:
    Handler() : refs_(1) {}
    virtual ~Handler() {}

    ULONG STDMETHODCALLTYPE AddRef() override { return InterlockedIncrement(&refs_); }

    ULONG STDMETHODCALLTYPE Release() override
    {
        ULONG r = InterlockedDecrement(&refs_);
        if (r == 0) delete this;
        return r;
    }

    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void **ppv) override
    {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == __uuidof(I)) {
            *ppv = static_cast<I *>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }

private:
    LONG refs_;
};

class ControllerHandler : public Handler<ICoreWebView2CreateCoreWebView2ControllerCompletedHandler>
{
public:
    HRESULT STDMETHODCALLTYPE Invoke(HRESULT result, ICoreWebView2Controller *controller) override
    {
        if (FAILED(result) || !controller) {
            handle_async_failure(FAILED(result) ? result : E_FAIL);
            return S_OK;
        }

        if (!g_hwnd || !IsWindow(g_hwnd)) {
            controller->Close();
            return S_OK;
        }

        g_controller = controller;
        g_controller->AddRef();
        controller->get_CoreWebView2(&g_webview);

        resize_webview();
        g_controller->put_IsVisible(TRUE);

        if (g_webview) {
            ICoreWebView2Settings *settings = nullptr;
            if (SUCCEEDED(g_webview->get_Settings(&settings)) && settings) {
                settings->put_AreDefaultContextMenusEnabled(FALSE);
                settings->put_IsStatusBarEnabled(FALSE);
                settings->put_AreDevToolsEnabled(FALSE);
                settings->Release();
            }
            /* show something while the backend connects: if the navigation never
               completes the user sees the address instead of a blank frame */
            std::wstring placeholder =
                L"<html><head><meta charset=\"utf-8\"><style>"
                L"body{font-family:system-ui,Segoe UI,sans-serif;background:#F5F6F8;color:#475467;"
                L"display:flex;align-items:center;justify-content:center;height:100vh;margin:0}"
                L"div{text-align:center;line-height:1.8}h3{font-weight:600;color:#101828;margin:0 0 6px}"
                L"p{margin:4px 0;font-size:13px}"
                L"code{background:#E4E7EC;color:#101828;padding:2px 8px;border-radius:6px;font-size:12px}"
                L"</style></head><body><div><h3>正在连接 kwifi 服务…</h3>"
                L"<p>如果一直停在这里，说明本地服务没有启动。</p>"
                L"<p><code>" + g_url + L"</code></p></div></body></html>";
            g_webview->NavigateToString(placeholder.c_str());
            g_webview->Navigate(g_url.c_str());
        }

        g_ready = true;
        return S_OK;
    }
};

class EnvironmentHandler : public Handler<ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler>
{
public:
    HRESULT STDMETHODCALLTYPE Invoke(HRESULT result, ICoreWebView2Environment *env) override
    {
        if (FAILED(result) || !env) {
            handle_async_failure(FAILED(result) ? result : E_FAIL);
            return S_OK;
        }
        if (!g_hwnd || !IsWindow(g_hwnd)) return S_OK;
        HRESULT hr = env->CreateCoreWebView2Controller(g_hwnd, new ControllerHandler());
        if (FAILED(hr)) {
            handle_async_failure(hr);
        }
        return S_OK;
    }
};

/* ---------------- window ---------------- */

extern "C" __declspec(dllexport) void kg_webview_close(void);

static void paint_status(HWND hwnd)
{
    PAINTSTRUCT ps;
    HDC hdc = BeginPaint(hwnd, &ps);
    RECT rc;
    GetClientRect(hwnd, &rc);
    if (g_bgBrush) FillRect(hdc, &rc, g_bgBrush);

    if (!g_ready && !g_statusMsg.empty()) {
        SetBkMode(hdc, TRANSPARENT);
        SetTextColor(hdc, g_failed ? RGB(0xB9, 0x1C, 0x1C) : RGB(0x47, 0x54, 0x67));
        HFONT font = CreateFontW(-15, 0, 0, 0, FW_MEDIUM, FALSE, FALSE, FALSE,
                                 DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
                                 CLEARTYPE_QUALITY, DEFAULT_PITCH | FF_SWISS, L"Microsoft YaHei UI");
        HFONT oldFont = font ? (HFONT)SelectObject(hdc, font) : NULL;

        RECT textRc = rc;
        InflateRect(&textRc, -32, -32);
        RECT calcRc = textRc;
        int th = DrawTextW(hdc, g_statusMsg.c_str(), -1, &calcRc,
                           DT_CENTER | DT_WORDBREAK | DT_CALCRECT);
        int avail = textRc.bottom - textRc.top;
        if (avail > th) {
            textRc.top += (avail - th) / 2;
        }
        DrawTextW(hdc, g_statusMsg.c_str(), -1, &textRc, DT_CENTER | DT_WORDBREAK);

        if (oldFont) SelectObject(hdc, oldFont);
        if (font) DeleteObject(font);
    }
    EndPaint(hwnd, &ps);
}

static LRESULT CALLBACK WndProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp)
{
    switch (msg) {
    case WM_SIZE:
        resize_webview();
        return 0;
    case WM_PAINT:
        paint_status(hwnd);
        return 0;
    case WM_SETFOCUS:
        if (g_controller) g_controller->MoveFocus(COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC);
        return 0;
    case WM_CLOSE:
        /* Release WebView2 renderer/controller when closing to tray so idle memory stays minimal */
        kg_webview_close();
        SetProcessWorkingSetSize(GetCurrentProcess(), (SIZE_T)-1, (SIZE_T)-1);
        return 0;
    case WM_DESTROY:
        g_hwnd = NULL;
        return 0;
    }
    return DefWindowProcW(hwnd, msg, wp, lp);
}

static bool init_webview(const wchar_t *dllPath, const wchar_t *userDataDir)
{
    HMODULE loader = LoadLibraryW(dllPath);
    if (!loader) return false;

    auto create = (CreateEnvFn)GetProcAddress(loader, "CreateCoreWebView2EnvironmentWithOptions");
    if (!create) return false;

    std::wstring data = userDataDir ? userDataDir : L"";
    g_userData = data;
    return SUCCEEDED(create(nullptr, data.empty() ? nullptr : data.c_str(),
                            nullptr, new EnvironmentHandler()));
}

/* ---------------- exported API ---------------- */

extern "C" {

__declspec(dllexport) HWND kg_webview_open(HINSTANCE inst, const wchar_t *url,
                                           const wchar_t *userDataDir,
                                           const wchar_t *dllPath)
{
    if (g_hwnd && IsWindow(g_hwnd)) {
        ShowWindow(g_hwnd, SW_RESTORE);
        SetForegroundWindow(g_hwnd);
        return g_hwnd;
    }

    CoInitializeEx(NULL, COINIT_APARTMENTTHREADED);

    g_url = url ? url : L"";
    g_dllPath = dllPath ? dllPath : L"";
    g_ready = false;
    g_failed = false;
    g_retriedFresh = false;
    g_lastError = S_OK;
    g_statusMsg = L"正在加载 kwifi 界面…";

    if (!g_bgBrush) {
        g_bgBrush = CreateSolidBrush(RGB(0xF5, 0xF6, 0xF8));
    }

    WNDCLASSEXW wc;
    ZeroMemory(&wc, sizeof(wc));
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = WndProc;
    wc.hInstance = inst;
    wc.lpszClassName = L"KwifiUiWindow";
    wc.hCursor = LoadCursorW(NULL, IDC_ARROW);
    wc.hbrBackground = g_bgBrush ? g_bgBrush : (HBRUSH)GetStockObject(WHITE_BRUSH);
    /* the icon lives in the executable (RT_GROUP_ICON 1); registering it on the
       class makes the title bar and the taskbar pick it up */
    wc.hIcon = (HICON)LoadImageW(inst, MAKEINTRESOURCEW(1), IMAGE_ICON, 32, 32,
                                 LR_DEFAULTCOLOR | LR_SHARED);
    wc.hIconSm = (HICON)LoadImageW(inst, MAKEINTRESOURCEW(1), IMAGE_ICON, 16, 16,
                                   LR_DEFAULTCOLOR | LR_SHARED);
    RegisterClassExW(&wc);

    RECT work;
    SystemParametersInfoW(SPI_GETWORKAREA, 0, &work, 0);
    int w = 1200, h = 860;
    if (work.right - work.left < w) w = work.right - work.left;
    if (work.bottom - work.top < h) h = work.bottom - work.top;
    int x = work.left + ((work.right - work.left) - w) / 2;
    int y = work.top + ((work.bottom - work.top) - h) / 2;

    g_hwnd = CreateWindowExW(0, wc.lpszClassName, L"kwifi",
                             WS_OVERLAPPEDWINDOW,
                             x, y, w, h, NULL, NULL, inst, NULL);
    if (!g_hwnd) return NULL;

    ShowWindow(g_hwnd, SW_SHOW);
    UpdateWindow(g_hwnd);

    if (!init_webview(dllPath, userDataDir)) {
        set_status_text(L"找不到 WebView2Loader.dll，无法显示界面。");
        MessageBoxW(g_hwnd, L"找不到 WebView2Loader.dll，无法显示界面。", L"kwifi",
                    MB_ICONERROR | MB_OK);
    }
    return g_hwnd;
}

__declspec(dllexport) BOOL kg_webview_alive(void)
{
    return g_hwnd && IsWindow(g_hwnd) ? TRUE : FALSE;
}

/* why the controller never appeared; the caller retries before reporting it */
__declspec(dllexport) BOOL kg_webview_failed(void)
{
    return g_failed ? TRUE : FALSE;
}

__declspec(dllexport) long kg_webview_last_error(void)
{
    return (long)g_lastError;
}

__declspec(dllexport) void kg_webview_show(void)
{
    if (!g_hwnd || !IsWindow(g_hwnd)) return;
    ShowWindow(g_hwnd, IsIconic(g_hwnd) ? SW_RESTORE : SW_SHOW);
    SetForegroundWindow(g_hwnd);
}

__declspec(dllexport) void kg_webview_close(void)
{
    if (g_webview) {
        g_webview->Release();
        g_webview = nullptr;
    }
    if (g_controller) {
        g_controller->Close();
        g_controller->Release();
        g_controller = nullptr;
    }
    HWND hwnd = g_hwnd;
    g_hwnd = NULL;
    if (hwnd && IsWindow(hwnd)) DestroyWindow(hwnd);
    g_ready = false;
    g_failed = false;
    g_retriedFresh = false;
    g_statusMsg.clear();
}

} /* extern "C" */
