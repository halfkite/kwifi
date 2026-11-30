#pragma once
#include <stddef.h>

typedef struct {
    char display_name[96];  /* e.g. "红米 K80 Pro", "联想小新平板 Pro GT" */
    char kind[32];          /* "手机" | "平板" | "电脑" | "主机" | "设备" */
    char icon[16];          /* "phone" | "tablet" | "laptop" | "console" | "device" */
} dev_identity_t;

void devid_init(void);
void devid_refresh_hosts_ics(void);
int  devid_lookup_hosts_ics(const char *ip, char *out, size_t cch);
void devid_queue_rdns(const char *ip);
int  devid_lookup_rdns(const char *ip, char *out, size_t cch);
void devid_clean_hostname(const char *raw, char *out, size_t cch);
void devid_identify(const char *hostname, const char *mac, dev_identity_t *out);
