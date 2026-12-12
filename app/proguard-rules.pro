-dontobfuscate
-keep class is.xyz.mpv.** { *; }
-keep class live.mehiz.mpvkt.util.NativePerfBridge {
    native <methods>;
}
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
