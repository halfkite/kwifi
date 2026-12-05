-keep class com.halfkite.kwifi.IShellService { *; }
-keep class com.halfkite.kwifi.IShellService$Stub { *; }
-keep class com.halfkite.kwifi.IShellService$Stub$Proxy { *; }
-keep class com.halfkite.kwifi.core.ShizukuShellService {
    public <init>(...);
    *;
}
-keep class rikka.shizuku.** { *; }
-dontwarn android.net.wifi.WifiManager
