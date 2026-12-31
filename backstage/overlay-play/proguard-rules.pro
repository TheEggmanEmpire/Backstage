-keep class moe.n4tsu.dextop.BackstageDesktopBridge {
    public static void install(android.content.Context);
    public void install(android.content.Context);
    public static moe.n4tsu.dextop.BackstageDesktopBridge INSTANCE;
}
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# The themes make the system bars transparent and Android 15 ignores their colours, so calls that set them, in
# libraries too, have no use.
-assumenosideeffects class android.view.Window {
    void setStatusBarColor(int);
    void setNavigationBarColor(int);
    void setNavigationBarDividerColor(int);
}

# The boot receivers stay apart from the code that starts the microphone service, instead of sharing merged classes.
-keep,allowshrinking,allowobfuscation class com.eggman.backstage.media.ScheduledNotificationReceiver* { *; }
-keep,allowshrinking,allowobfuscation class com.eggman.backstage.schedule.ScheduleBootReceiver* { *; }
-keep,allowshrinking,allowobfuscation class com.eggman.backstage.voice.WakeWord { *; }
-keep,allowshrinking,allowobfuscation class com.eggman.backstage.voice.WakeWord$* { *; }
-keep,allowshrinking,allowobfuscation class com.eggman.backstage.voice.WakeWordAlerts { *; }
-keep,allowshrinking,allowobfuscation class com.eggman.backstage.voice.WakeWordService* { *; }
