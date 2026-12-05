package com.halfkite.kwifi;

import android.app.Application;
import com.halfkite.kwifi.core.ConfigStore;
import com.halfkite.kwifi.core.GuardService;
import com.halfkite.kwifi.core.HotspotEngine;
import com.halfkite.kwifi.core.PrivilegeExecutor;

public final class KwifiApp extends Application {
    private ConfigStore store;
    private PrivilegeExecutor priv;
    private HotspotEngine engine;

    @Override
    public void onCreate() {
        super.onCreate();
        store = new ConfigStore(this);
        priv = new PrivilegeExecutor(this);
        engine = new HotspotEngine(this, store, priv);
        engine.start();
        if (store.isGuardEnabled()) {
            try {
                GuardService.sync(this, true);
            } catch (Throwable ignored) {}
        }
    }

    public ConfigStore getStore() {
        return store;
    }

    public PrivilegeExecutor getPriv() {
        return priv;
    }

    public HotspotEngine getEngine() {
        return engine;
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN && !store.isGuardEnabled()) {
            engine.pausePolling();
        }
    }
}
