# Proguard rules for NoteIt
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# kotlinx.serialization (covers model, documents, sync, update, and nested serializers)
-keep class kotlinx.serialization.** { *; }
-keep class com.noteit.app.model.** { *; }
-keep @kotlinx.serialization.Serializable class * { *; }
-keepclassmembers class **$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class **$*serializer { *; }
-keepclassmembers enum com.noteit.app.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# PdfiumAndroid JNI native methods and callbacks
-keep class io.legere.pdfiumandroid.** { *; }
-keepclasseswithmembernames class io.legere.pdfiumandroid.** {
    native <methods>;
}

# WorkManager workers instantiated by reflection
-keep class com.noteit.app.sync.DriveSyncWorker { *; }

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

# pdfbox-android (org.bouncycastle excluded; optional JPEG 2000 filter unused; NoteIt only exports unencrypted PDF overlays)
-dontwarn org.bouncycastle.**
-dontwarn com.tom_roush.pdfbox.pdmodel.encryption.**
-dontwarn com.gemalto.jp2.JP2Decoder
-dontwarn com.gemalto.jp2.JP2Encoder
