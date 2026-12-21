# Proguard rules for NoteIt
-keepattributes *Annotation*
-keep class kotlinx.serialization.** { *; }
-keep class com.noteit.app.model.** { *; }

# Jetpack Ink & JNI native loader
-keepattributes RuntimeVisible*Annotation*
-keep class androidx.ink.nativeloader.NativeLoader { *; }
-keep class androidx.ink.nativeloader.UsedByNative
-keep @androidx.ink.nativeloader.UsedByNative class * {
    <init>();
}
-keepclassmembers class * {
    @androidx.ink.nativeloader.UsedByNative *;
}
-keepclasseswithmembernames class androidx.ink.** {
    native <methods>;
}
-keep class androidx.ink.** { *; }
-keep class androidx.input.motionprediction.** { *; }
