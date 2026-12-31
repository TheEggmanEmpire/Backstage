# R8 rules added to the Dextop :app release build by backstage/dextop-integration.gradle.

# The Backstage agent library: components are referenced from the merged manifest, the init provider
# reaches the glue reflectively, and tool/provider schemas are (de)serialised by name.
-keep class com.eggman.backstage.** { *; }
-keepnames class com.eggman.backstage.**

# Glue compiled into :app (backstage/dextop-glue/kotlin). BackstageInitProvider calls
# moe.n4tsu.dextop.BackstageDesktopBridge.install(Context) via reflection.
-keep class moe.n4tsu.dextop.Backstage** { *; }

# Kotlin metadata keeps reflection-friendly signatures of the kept classes.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Kotlin*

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
