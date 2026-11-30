#pragma once
#include <windows.h>

typedef enum {
    AS_METHOD_NONE = 0,
    AS_METHOD_TASK = 1,
    AS_METHOD_LEGACY_RUN = 2,
    AS_METHOD_LEGACY_STARTUP = 3
} autostart_method_t;

typedef struct {
    int enabled;
    autostart_method_t method;
    int path_match;
    int legacy_found;
    int access_denied;
    wchar_t command[1024];
} autostart_info_t;

void autostart_init(const wchar_t *exe_path, const wchar_t *exe_dir);
int  autostart_is_elevated(void);
BOOL autostart_interactive_sid(wchar_t *out, size_t cch);
void autostart_query(autostart_info_t *info);
int  autostart_apply_elevated(int enable, const wchar_t *target_sid,
                              wchar_t *err_out, int err_cch);
int  autostart_set(int enable, autostart_info_t *out_info,
                   wchar_t *err_out, int err_cch);
int  autostart_build_task_xml(const wchar_t *sid, const wchar_t *exe_path,
                              const wchar_t *exe_dir, wchar_t *out, size_t cch);
