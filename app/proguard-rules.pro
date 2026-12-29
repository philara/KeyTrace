# Compose Keyboard ProGuard Rules

# Keep Android component entry points declared in AndroidManifest.xml
-keep class org.philara.keytrace.service.ComposeInputMethodService { *; }
-keep class org.philara.keytrace.MainActivity { *; }

# Keep Parcelable implementations
-keep class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator *;
}

# Preserve enum values, valueOf, and enum constant fields
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static final ** *;
}

# Keep project data models and enums
-keep enum org.philara.keytrace.** { *; }
-keep class org.philara.keytrace.data.** { *; }


# EmojiCompat.init(Context) is invoked reflectively by EmojiCatalog.maybeInitEmojiCompat.
# emoji2 ships no consumer rules, so R8 may strip or rename it in a release build;
# keep it so the reflective call keeps working (the version filter stays the gate).
-keep class androidx.emoji2.text.EmojiCompat {
    public static androidx.emoji2.text.EmojiCompat init(android.content.Context);
}

-dontwarn com.google.android.gms.**
-dontwarn org.jetbrains.kotlinx.**

# Keep attributes for debugging & stack traces
-keepattributes SourceFile,LineNumberTable
-keepattributes *Annotation*
-keepattributes Signature
-keepattributes InnerClasses
-keepattributes EnclosingMethod
# Keep sherpa-onnx JNI bindings: native code calls into these classes
# by name, which R8 cannot see from bytecode alone.
-keep class com.k2fsa.sherpa.onnx.** { *; }
