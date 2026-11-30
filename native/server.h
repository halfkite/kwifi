#pragma once
#include <windows.h>
#include "autostart.h"

/* native/server.c */
int   srv_write_wv2_loader(const wchar_t *path);
DWORD srv_wv2_loader_size(void);
void  srv_start(HINSTANCE inst, const wchar_t *exeDir, const wchar_t *dataDir, int port);
void  srv_stop(void);

/* native/kwifi.c - exposed to the backend */
void kwifi_autostart_query(autostart_info_t *info);
int  kwifi_autostart_set(int enable, autostart_info_t *info, wchar_t *err, int err_cch);
void kwifi_request_show_ui(void);
void kwifi_request_exit(void);
int  kwifi_is_admin(void);
void kwifi_request_elevation(void);
