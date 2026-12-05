package com.halfkite.kwifi;

interface IShellService {
    void destroy();
    String exec(String cmd, int timeoutMs);
    int getUid();
}
