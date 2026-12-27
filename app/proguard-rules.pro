# ClipMD ProGuard / R8 Rules
# Keep Android entry points intact during shrinking and obfuscation.

-keep class com.example.MainActivity { *; }
-keep class com.example.ClipboardMonitorService { *; }
-keep class com.example.BootReceiver { *; }
-keep class com.example.SaveClipActivity { *; }

# Keep DynamicAnimation spring classes used by the floating overlay button.
-keep class androidx.dynamicanimation.** { *; }

# Preserve source file and line numbers for clean crash stack traces.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Strip verbose debug logs in release builds.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
