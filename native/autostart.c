/*
 * autostart.c - single-mechanism zero-confirmation autostart for kwifi.
 *
 * Uses Windows Task Scheduler (\KwifiAutoStart) with HighestAvailable run level
 * and InteractiveToken logon type so logon starts kwifi.exe --tray elevated
 * in the user's desktop session with zero UAC prompts.
 */

#define WIN32_LEAN_AND_MEAN
#ifndef UNICODE
#define UNICODE
#endif
#ifndef _UNICODE
#define _UNICODE
#endif

#include <windows.h>
#include <shellapi.h>
#include <shlobj.h>
#include <tlhelp32.h>
#include <sddl.h>
#include <winsvc.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <wchar.h>

#include "autostart.h"

#define KWIFI_TASK_NAME   L"\\KwifiAutoStart"
#define KWIFI_LEGACY_TASK L"\\Kwifi\\KwifiElevated"
#define KWIFI_LEGACY_SVC  L"kwifi"

static wchar_t g_exe[MAX_PATH];
static wchar_t g_dir[MAX_PATH];

void autostart_init(const wchar_t *exe_path, const wchar_t *exe_dir)
{
    if (exe_path) lstrcpynW(g_exe, exe_path, MAX_PATH);
    if (exe_dir) lstrcpynW(g_dir, exe_dir, MAX_PATH);
}

int autostart_is_elevated(void)
{
    HANDLE token = NULL;
    TOKEN_ELEVATION info;
    DWORD len = 0;
    if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token)) return 0;
    BOOL ok = GetTokenInformation(token, TokenElevation, &info, sizeof(info), &len) &&
              info.TokenIsElevated;
    CloseHandle(token);
    return ok ? 1 : 0;
}

static BOOL sid_of_process(DWORD pid, wchar_t *out, size_t cch)
{
    HANDLE proc = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid);
    if (!proc) return FALSE;

    HANDLE token = NULL;
    BOOL ok = FALSE;
    if (OpenProcessToken(proc, TOKEN_QUERY, &token)) {
        DWORD need = 0;
        GetTokenInformation(token, TokenUser, NULL, 0, &need);
        if (need) {
            void *buf = malloc(need);
            if (buf && GetTokenInformation(token, TokenUser, buf, need, &need)) {
                TOKEN_USER *tu = (TOKEN_USER *)buf;
                LPWSTR str = NULL;
                if (ConvertSidToStringSidW(tu->User.Sid, &str)) {
                    lstrcpynW(out, str, (int)cch);
                    LocalFree(str);
                    ok = TRUE;
                }
            }
            free(buf);
        }
        CloseHandle(token);
    }
    CloseHandle(proc);
    return ok;
}

BOOL autostart_interactive_sid(wchar_t *out, size_t cch)
{
    if (!out || cch == 0) return FALSE;
    out[0] = 0;

    HWND tray = FindWindowW(L"Shell_TrayWnd", NULL);
    if (tray) {
        DWORD pid = 0;
        GetWindowThreadProcessId(tray, &pid);
        if (pid && sid_of_process(pid, out, cch)) return TRUE;
    }

    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snap == INVALID_HANDLE_VALUE) return FALSE;

    PROCESSENTRY32W pe;
    ZeroMemory(&pe, sizeof(pe));
    pe.dwSize = sizeof(pe);
    BOOL ok = FALSE;
    if (Process32FirstW(snap, &pe)) {
        do {
            if (_wcsicmp(pe.szExeFile, L"explorer.exe") == 0) {
                if (sid_of_process(pe.th32ProcessID, out, cch)) {
                    ok = TRUE;
                    break;
                }
            }
        } while (Process32NextW(snap, &pe));
    }
    CloseHandle(snap);
    return ok;
}

static BOOL run_capture(wchar_t *cmdline, DWORD timeoutMs, char *out, size_t outCap, DWORD *exitCode)
{
    if (out && outCap) out[0] = 0;
    if (exitCode) *exitCode = 1;

    SECURITY_ATTRIBUTES sa;
    ZeroMemory(&sa, sizeof(sa));
    sa.nLength = sizeof(sa);
    sa.bInheritHandle = TRUE;

    HANDLE rd = NULL, wr = NULL;
    if (!CreatePipe(&rd, &wr, &sa, 0)) return FALSE;
    SetHandleInformation(rd, HANDLE_FLAG_INHERIT, 0);

    STARTUPINFOW si;
    PROCESS_INFORMATION pi;
    ZeroMemory(&si, sizeof(si));
    si.cb = sizeof(si);
    si.dwFlags = STARTF_USESTDHANDLES | STARTF_USESHOWWINDOW;
    si.wShowWindow = SW_HIDE;
    si.hStdOutput = wr;
    si.hStdError = wr;
    si.hStdInput = NULL;
    ZeroMemory(&pi, sizeof(pi));

    BOOL started = CreateProcessW(NULL, cmdline, NULL, NULL, TRUE, CREATE_NO_WINDOW,
                                  NULL, NULL, &si, &pi);
    CloseHandle(wr);
    if (!started) {
        CloseHandle(rd);
        return FALSE;
    }

    size_t total = 0;
    if (out && outCap > 1) {
        char chunk[1024];
        DWORD got = 0;
        while (ReadFile(rd, chunk, sizeof(chunk), &got, NULL) && got > 0) {
            size_t avail = outCap - 1 - total;
            if (avail > 0) {
                size_t copy = got < avail ? got : avail;
                memcpy(out + total, chunk, copy);
                total += copy;
            }
        }
        out[total] = 0;
    } else {
        char sink[512];
        DWORD got = 0;
        while (ReadFile(rd, sink, sizeof(sink), &got, NULL) && got > 0) {}
    }
    CloseHandle(rd);

    DWORD wait = WaitForSingleObject(pi.hProcess, timeoutMs);
    DWORD code = 1;
    if (wait == WAIT_OBJECT_0) {
        GetExitCodeProcess(pi.hProcess, &code);
    } else {
        TerminateProcess(pi.hProcess, 1);
    }
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    if (exitCode) *exitCode = code;
    return wait == WAIT_OBJECT_0;
}

static void xml_escape(const wchar_t *src, wchar_t *dst, size_t cch)
{
    if (!dst || cch == 0) return;
    size_t j = 0;
    for (size_t i = 0; src && src[i]; i++) {
        const wchar_t *rep = NULL;
        switch (src[i]) {
        case L'&':  rep = L"&amp;"; break;
        case L'<':  rep = L"&lt;"; break;
        case L'>':  rep = L"&gt;"; break;
        case L'"':  rep = L"&quot;"; break;
        case L'\'': rep = L"&apos;"; break;
        }
        if (rep) {
            size_t rlen = wcslen(rep);
            if (j + rlen >= cch) break;
            memcpy(dst + j, rep, rlen * sizeof(wchar_t));
            j += rlen;
        } else {
            if (j + 1 >= cch) break;
            dst[j++] = src[i];
        }
    }
    dst[j] = 0;
}

static void xml_unescape_in_place(wchar_t *s)
{
    if (!s) return;
    wchar_t *r = s, *w = s;
    while (*r) {
        if (*r == L'&') {
            if (wcsncmp(r, L"&amp;", 5) == 0)       { *w++ = L'&';  r += 5; continue; }
            if (wcsncmp(r, L"&lt;", 4) == 0)        { *w++ = L'<';  r += 4; continue; }
            if (wcsncmp(r, L"&gt;", 4) == 0)        { *w++ = L'>';  r += 4; continue; }
            if (wcsncmp(r, L"&quot;", 6) == 0)      { *w++ = L'"';  r += 6; continue; }
            if (wcsncmp(r, L"&apos;", 6) == 0)      { *w++ = L'\''; r += 6; continue; }
        }
        *w++ = *r++;
    }
    *w = 0;
}

static void trim_ws_and_quotes(wchar_t *s)
{
    if (!s) return;
    size_t len = wcslen(s);
    size_t start = 0;
    while (start < len && (s[start] == L' ' || s[start] == L'\t' ||
           s[start] == L'\r' || s[start] == L'\n')) {
        start++;
    }
    while (len > start && (s[len - 1] == L' ' || s[len - 1] == L'\t' ||
           s[len - 1] == L'\r' || s[len - 1] == L'\n')) {
        len--;
    }
    if (len - start >= 2 && s[start] == L'"' && s[len - 1] == L'"') {
        start++;
        len--;
    }
    if (start > 0) memmove(s, s + start, (len - start) * sizeof(wchar_t));
    s[len - start] = 0;
}

int autostart_build_task_xml(const wchar_t *sid, const wchar_t *exe_path,
                             const wchar_t *exe_dir, wchar_t *out, size_t cch)
{
    if (!sid || !sid[0] || !exe_path || !exe_path[0] || !out || cch < 512) return 0;

    wchar_t xSid[256], xExe[MAX_PATH * 2], xDir[MAX_PATH * 2];
    xml_escape(sid, xSid, 256);
    xml_escape(exe_path, xExe, MAX_PATH * 2);
    xml_escape(exe_dir && exe_dir[0] ? exe_dir : L"", xDir, MAX_PATH * 2);

    int n = _snwprintf(
        out, cch,
        L"<?xml version=\"1.0\" encoding=\"UTF-16\"?>\r\n"
        L"<Task version=\"1.2\" xmlns=\"http://schemas.microsoft.com/windows/2004/02/mit/task\">\r\n"
        L"  <RegistrationInfo>\r\n"
        L"    <Description>kwifi elevated tray autostart</Description>\r\n"
        L"  </RegistrationInfo>\r\n"
        L"  <Triggers>\r\n"
        L"    <LogonTrigger>\r\n"
        L"      <Enabled>true</Enabled>\r\n"
        L"      <UserId>%ls</UserId>\r\n"
        L"      <Delay>PT3S</Delay>\r\n"
        L"    </LogonTrigger>\r\n"
        L"  </Triggers>\r\n"
        L"  <Principals>\r\n"
        L"    <Principal id=\"Author\">\r\n"
        L"      <UserId>%ls</UserId>\r\n"
        L"      <LogonType>InteractiveToken</LogonType>\r\n"
        L"      <RunLevel>HighestAvailable</RunLevel>\r\n"
        L"    </Principal>\r\n"
        L"  </Principals>\r\n"
        L"  <Settings>\r\n"
        L"    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>\r\n"
        L"    <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>\r\n"
        L"    <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>\r\n"
        L"    <AllowHardTerminate>true</AllowHardTerminate>\r\n"
        L"    <StartWhenAvailable>true</StartWhenAvailable>\r\n"
        L"    <RunOnlyIfNetworkAvailable>false</RunOnlyIfNetworkAvailable>\r\n"
        L"    <IdleSettings>\r\n"
        L"      <StopOnIdleEnd>false</StopOnIdleEnd>\r\n"
        L"      <RestartOnIdle>false</RestartOnIdle>\r\n"
        L"    </IdleSettings>\r\n"
        L"    <AllowStartOnDemand>true</AllowStartOnDemand>\r\n"
        L"    <Enabled>true</Enabled>\r\n"
        L"    <Hidden>false</Hidden>\r\n"
        L"    <RunOnlyIfIdle>false</RunOnlyIfIdle>\r\n"
        L"    <WakeToRun>false</WakeToRun>\r\n"
        L"    <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>\r\n"
        L"    <Priority>7</Priority>\r\n"
        L"  </Settings>\r\n"
        L"  <Actions Context=\"Author\">\r\n"
        L"    <Exec>\r\n"
        L"      <Command>%ls</Command>\r\n"
        L"      <Arguments>--tray</Arguments>\r\n"
        L"%ls%ls%ls"
        L"    </Exec>\r\n"
        L"  </Actions>\r\n"
        L"</Task>\r\n",
        xSid, xSid, xExe,
        xDir[0] ? L"      <WorkingDirectory>" : L"",
        xDir[0] ? xDir : L"",
        xDir[0] ? L"</WorkingDirectory>\r\n" : L"");

    return (n > 0 && (size_t)n < cch) ? 1 : 0;
}

static BOOL write_utf16le_bom_file(const wchar_t *path, const wchar_t *text)
{
    HANDLE h = CreateFileW(path, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS,
                           FILE_ATTRIBUTE_NORMAL, NULL);
    if (h == INVALID_HANDLE_VALUE) return FALSE;

    WORD bom = 0xFEFF;
    DWORD w = 0;
    BOOL ok = WriteFile(h, &bom, sizeof(bom), &w, NULL);
    if (ok && text && text[0]) {
        DWORD bytes = (DWORD)(wcslen(text) * sizeof(wchar_t));
        ok = WriteFile(h, text, bytes, &w, NULL) && (w == bytes);
    }
    CloseHandle(h);
    return ok;
}

/* Parse an XML tag from schtasks /query /xml output (may be UTF-16 or UTF-8/ACP) */
static BOOL extract_xml_tag(const char *raw, size_t rawLen,
                            const wchar_t *openTag, const wchar_t *closeTag,
                            wchar_t *out, size_t cch)
{
    if (!out || cch == 0) return FALSE;
    out[0] = 0;
    if (!raw || rawLen == 0) return FALSE;

    wchar_t *wbuf = NULL;
    if (rawLen >= 2 && (unsigned char)raw[0] == 0xFF && (unsigned char)raw[1] == 0xFE) {
        size_t wlen = (rawLen - 2) / 2;
        wbuf = (wchar_t *)malloc((wlen + 1) * sizeof(wchar_t));
        if (!wbuf) return FALSE;
        memcpy(wbuf, raw + 2, wlen * sizeof(wchar_t));
        wbuf[wlen] = 0;
    } else {
        int needed = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, raw, (int)rawLen, NULL, 0);
        UINT cp = CP_UTF8;
        DWORD flags = MB_ERR_INVALID_CHARS;
        if (needed <= 0) {
            cp = CP_ACP;
            flags = 0;
            needed = MultiByteToWideChar(cp, flags, raw, (int)rawLen, NULL, 0);
        }
        if (needed <= 0) return FALSE;
        wbuf = (wchar_t *)malloc(((size_t)needed + 1) * sizeof(wchar_t));
        if (!wbuf) return FALSE;
        MultiByteToWideChar(cp, flags, raw, (int)rawLen, wbuf, needed);
        wbuf[needed] = 0;
    }

    BOOL found = FALSE;
    wchar_t *s = wcsstr(wbuf, openTag);
    if (s) {
        s += wcslen(openTag);
        wchar_t *e = wcsstr(s, closeTag);
        if (e && e >= s) {
            size_t len = (size_t)(e - s);
            if (len >= cch) len = cch - 1;
            wcsncpy(out, s, len);
            out[len] = 0;
            xml_unescape_in_place(out);
            trim_ws_and_quotes(out);
            found = TRUE;
        }
    }
    free(wbuf);
    return found;
}

/* ---------------- legacy detection & cleanup ---------------- */

static BOOL startup_lnk_path(wchar_t *out, DWORD cch)
{
    wchar_t dir[MAX_PATH] = {0};
    if (FAILED(SHGetFolderPathW(NULL, CSIDL_STARTUP, NULL, 0, dir))) return FALSE;
    _snwprintf(out, cch, L"%s\\kwifi.lnk", dir);
    return TRUE;
}

static BOOL has_legacy_startup(void)
{
    wchar_t lnk[MAX_PATH * 2];
    if (!startup_lnk_path(lnk, MAX_PATH * 2)) return FALSE;
    return GetFileAttributesW(lnk) != INVALID_FILE_ATTRIBUTES;
}

static void remove_legacy_startup(void)
{
    wchar_t lnk[MAX_PATH * 2];
    if (!startup_lnk_path(lnk, MAX_PATH * 2)) return;
    DeleteFileW(lnk);
}

static BOOL read_run_key(HKEY root, const wchar_t *subkey, wchar_t *out, size_t cch)
{
    HKEY key = NULL;
    if (RegOpenKeyExW(root, subkey, 0, KEY_QUERY_VALUE, &key) != ERROR_SUCCESS) return FALSE;
    wchar_t val[1024] = {0};
    DWORD cb = sizeof(val), type = 0;
    LONG rc = RegQueryValueExW(key, L"Kwifi", NULL, &type, (BYTE *)val, &cb);
    RegCloseKey(key);
    if (rc == ERROR_SUCCESS && type == REG_SZ) {
        if (out && cch) lstrcpynW(out, val, (int)cch);
        return TRUE;
    }
    return FALSE;
}

static BOOL has_legacy_run(const wchar_t *sid, wchar_t *out, size_t cch)
{
    if (read_run_key(HKEY_CURRENT_USER, L"Software\\Microsoft\\Windows\\CurrentVersion\\Run", out, cch)) {
        return TRUE;
    }
    if (sid && sid[0]) {
        wchar_t path[512];
        _snwprintf(path, 512, L"%s\\Software\\Microsoft\\Windows\\CurrentVersion\\Run", sid);
        if (read_run_key(HKEY_USERS, path, out, cch)) return TRUE;
    }
    return FALSE;
}

static void delete_reg_value(HKEY root, const wchar_t *subkey, const wchar_t *valName)
{
    HKEY key = NULL;
    if (RegOpenKeyExW(root, subkey, 0, KEY_SET_VALUE, &key) != ERROR_SUCCESS) return;
    RegDeleteValueW(key, valName);
    RegCloseKey(key);
}

static void cleanup_legacy_user(const wchar_t *sid)
{
    remove_legacy_startup();
    delete_reg_value(HKEY_CURRENT_USER,
                     L"Software\\Microsoft\\Windows\\CurrentVersion\\Run", L"Kwifi");
    delete_reg_value(HKEY_CURRENT_USER,
                     L"Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\StartupApproved\\Run",
                     L"Kwifi");
    if (sid && sid[0]) {
        wchar_t path[512];
        _snwprintf(path, 512, L"%s\\Software\\Microsoft\\Windows\\CurrentVersion\\Run", sid);
        delete_reg_value(HKEY_USERS, path, L"Kwifi");
        _snwprintf(path, 512,
                   L"%s\\Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\StartupApproved\\Run", sid);
        delete_reg_value(HKEY_USERS, path, L"Kwifi");
    }
}

static BOOL has_legacy_service(void)
{
    SC_HANDLE scm = OpenSCManagerW(NULL, NULL, SC_MANAGER_CONNECT);
    if (!scm) return FALSE;
    SC_HANDLE svc = OpenServiceW(scm, KWIFI_LEGACY_SVC, SERVICE_QUERY_STATUS);
    BOOL found = svc != NULL;
    if (svc) CloseServiceHandle(svc);
    CloseServiceHandle(scm);
    return found;
}

static void remove_legacy_service(void)
{
    SC_HANDLE scm = OpenSCManagerW(NULL, NULL, SC_MANAGER_CONNECT);
    if (!scm) return;
    SC_HANDLE svc = OpenServiceW(scm, KWIFI_LEGACY_SVC,
                                 SERVICE_STOP | DELETE | SERVICE_QUERY_STATUS);
    if (svc) {
        SERVICE_STATUS st;
        if (ControlService(svc, SERVICE_CONTROL_STOP, &st)) {
            for (int i = 0; i < 30; i++) {
                Sleep(200);
                if (!QueryServiceStatus(svc, &st) || st.dwCurrentState == SERVICE_STOPPED) break;
            }
        }
        DeleteService(svc);
        CloseServiceHandle(svc);
    }
    CloseServiceHandle(scm);
}

static BOOL has_legacy_task(void)
{
    wchar_t cmd[256];
    DWORD code = 1;
    _snwprintf(cmd, 256, L"schtasks.exe /query /tn \"%s\"", KWIFI_LEGACY_TASK);
    return run_capture(cmd, 10000, NULL, 0, &code) && code == 0;
}

static void remove_legacy_task(void)
{
    wchar_t cmd[256];
    DWORD code = 1;
    _snwprintf(cmd, 256, L"schtasks.exe /delete /tn \"%s\" /f", KWIFI_LEGACY_TASK);
    run_capture(cmd, 15000, NULL, 0, &code);
}

static void cleanup_legacy_admin(void)
{
    remove_legacy_task();
    remove_legacy_service();
}

/* ---------------- query & set ---------------- */

void autostart_query(autostart_info_t *info)
{
    if (!info) return;
    ZeroMemory(info, sizeof(*info));

    wchar_t sid[128] = {0};
    autostart_interactive_sid(sid, 128);

    wchar_t legacyCmd[1024] = {0};
    BOOL hasRun = has_legacy_run(sid, legacyCmd, 1024);
    BOOL hasLnk = has_legacy_startup();
    BOOL hasSvc = has_legacy_service();
    BOOL hasOldTask = has_legacy_task();
    if (hasRun || hasLnk || hasSvc || hasOldTask) {
        info->legacy_found = 1;
    }

    wchar_t qcmd[256];
    _snwprintf(qcmd, 256, L"schtasks.exe /query /tn \"%s\" /xml", KWIFI_TASK_NAME);
    char raw[16384] = {0};
    DWORD code = 1;
    BOOL ran = run_capture(qcmd, 15000, raw, sizeof(raw), &code);

    if (ran && code == 0) {
        info->enabled = 1;
        info->method = AS_METHOD_TASK;

        wchar_t exe[1024] = {0}, args[512] = {0};
        extract_xml_tag(raw, strlen(raw), L"<Command>", L"</Command>", exe, 1024);
        extract_xml_tag(raw, strlen(raw), L"<Arguments>", L"</Arguments>", args, 512);
        if (exe[0]) {
            if (args[0]) _snwprintf(info->command, 1024, L"\"%ls\" %ls", exe, args);
            else _snwprintf(info->command, 1024, L"\"%ls\"", exe);
            info->path_match = (_wcsicmp(exe, g_exe) == 0) ? 1 : 0;
        }
        return;
    }

    if (ran && (strstr(raw, "Access is denied") || strstr(raw, "0x80070005"))) {
        info->access_denied = 1;
    }

    if (hasRun) {
        info->enabled = 1;
        info->method = AS_METHOD_LEGACY_RUN;
        lstrcpynW(info->command, legacyCmd, 1024);
        return;
    }
    if (hasLnk) {
        info->enabled = 1;
        info->method = AS_METHOD_LEGACY_STARTUP;
        _snwprintf(info->command, 1024, L"\"%ls\" --tray", g_exe);
        return;
    }

    info->enabled = 0;
    info->method = AS_METHOD_NONE;
}

int autostart_apply_elevated(int enable, const wchar_t *target_sid,
                             wchar_t *err_out, int err_cch)
{
    if (err_out && err_cch > 0) err_out[0] = 0;

    wchar_t sid[128] = {0};
    if (target_sid && target_sid[0]) {
        lstrcpynW(sid, target_sid, 128);
    } else if (!autostart_interactive_sid(sid, 128)) {
        if (!sid_of_process(GetCurrentProcessId(), sid, 128)) {
            if (err_out && err_cch > 0) lstrcpynW(err_out, L"无法获取当前桌面用户 SID", err_cch);
            return 1;
        }
    }

    cleanup_legacy_user(sid);
    cleanup_legacy_admin();

    if (!enable) {
        wchar_t dcmd[256];
        DWORD code = 0;
        _snwprintf(dcmd, 256, L"schtasks.exe /delete /tn \"%s\" /f", KWIFI_TASK_NAME);
        run_capture(dcmd, 15000, NULL, 0, &code);
        return 0;
    }

    wchar_t xml[8192];
    if (!autostart_build_task_xml(sid, g_exe, g_dir, xml, 8192)) {
        if (err_out && err_cch > 0) lstrcpynW(err_out, L"生成计划任务配置失败", err_cch);
        return 1;
    }

    wchar_t tmpDir[MAX_PATH] = {0};
    if (GetTempPathW(MAX_PATH, tmpDir) == 0 || !tmpDir[0]) {
        lstrcpynW(tmpDir, g_dir, MAX_PATH);
        lstrcatW(tmpDir, L"\\");
    }
    wchar_t xmlPath[MAX_PATH * 2];
    _snwprintf(xmlPath, MAX_PATH * 2, L"%skwifi-task-%lu.xml", tmpDir, (unsigned long)GetCurrentProcessId());
    if (!write_utf16le_bom_file(xmlPath, xml)) {
        if (err_out && err_cch > 0) lstrcpynW(err_out, L"写入临时任务配置失败", err_cch);
        return 1;
    }

    wchar_t cmd[MAX_PATH * 3];
    _snwprintf(cmd, MAX_PATH * 3, L"schtasks.exe /create /tn \"%s\" /xml \"%s\" /f",
               KWIFI_TASK_NAME, xmlPath);
    char out[2048] = {0};
    DWORD code = 1;
    BOOL ran = run_capture(cmd, 30000, out, sizeof(out), &code);
    DeleteFileW(xmlPath);

    if (!ran || code != 0) {
        if (err_out && err_cch > 0) {
            _snwprintf(err_out, err_cch, L"注册计划任务失败（代码 %lu）", (unsigned long)code);
        }
        return 1;
    }
    return 0;
}

int autostart_set(int enable, autostart_info_t *out_info,
                  wchar_t *err_out, int err_cch)
{
    if (err_out && err_cch > 0) err_out[0] = 0;

    int rc = 0;
    if (autostart_is_elevated()) {
        rc = autostart_apply_elevated(enable, NULL, err_out, err_cch);
    } else {
        wchar_t sid[128] = {0};
        if (!autostart_interactive_sid(sid, 128)) sid_of_process(GetCurrentProcessId(), sid, 128);

        if (!enable) {
            cleanup_legacy_user(sid);

            wchar_t qcmd[256];
            DWORD qcode = 1;
            _snwprintf(qcmd, 256, L"schtasks.exe /query /tn \"%s\"", KWIFI_TASK_NAME);
            BOOL hasNewTask = run_capture(qcmd, 10000, NULL, 0, &qcode) && qcode == 0;
            BOOL hasOldTask = has_legacy_task();
            BOOL hasSvc = has_legacy_service();
            if (!hasNewTask && !hasOldTask && !hasSvc) {
                if (out_info) autostart_query(out_info);
                return 0;
            }
        }

        wchar_t params[512];
        if (sid[0]) {
            _snwprintf(params, 512, L"--autostart %s --sid %s",
                       enable ? L"on" : L"off", sid);
        } else {
            _snwprintf(params, 512, L"--autostart %s", enable ? L"on" : L"off");
        }

        SHELLEXECUTEINFOW sei;
        ZeroMemory(&sei, sizeof(sei));
        sei.cbSize = sizeof(sei);
        sei.fMask = SEE_MASK_NOCLOSEPROCESS;
        sei.lpVerb = L"runas";
        sei.lpFile = g_exe;
        sei.lpParameters = params;
        sei.nShow = SW_HIDE;

        if (!ShellExecuteExW(&sei)) {
            DWORD err = GetLastError();
            if (err_out && err_cch > 0) {
                if (err == ERROR_CANCELLED) {
                    lstrcpynW(err_out, L"已取消管理员授权，未修改开机自启", err_cch);
                } else {
                    _snwprintf(err_out, err_cch, L"请求管理员权限失败（代码 %lu）", (unsigned long)err);
                }
            }
            if (out_info) autostart_query(out_info);
            return 1;
        }

        if (sei.hProcess) {
            WaitForSingleObject(sei.hProcess, 30000);
            DWORD code = 1;
            GetExitCodeProcess(sei.hProcess, &code);
            CloseHandle(sei.hProcess);
            rc = (code == 0) ? 0 : 1;
            if (rc != 0 && err_out && err_cch > 0 && !err_out[0]) {
                lstrcpynW(err_out, L"更新计划任务失败，请以管理员身份运行后重试", err_cch);
            }
        }
    }

    if (out_info) autostart_query(out_info);
    return rc;
}
