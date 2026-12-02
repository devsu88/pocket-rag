# Preserve stack trace source files and line numbers for Play Console deobfuscation
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Keep LiteRT-LM native JNI classes and callbacks
-keep class com.google.ai.edge.litertlm.** { *; }
-dontwarn com.google.ai.edge.litertlm.**

# Keep Room database, entities, DAOs, and TypeConverters
-keep class com.pocketrag.app.data.local.** { *; }

# Keep Hilt WorkManager assisted worker constructors
-keep class com.pocketrag.app.worker.IndexingWorker { *; }
-keep class com.pocketrag.app.worker.ModelDownloadWorker { *; }
-keep class com.pocketrag.app.worker.IndexingActionReceiver { *; }
-keepclassmembers class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters, ...);
}

# Keep PDFBox-Android font/PDF internals & ignore optional BouncyCastle crypto providers
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn com.tom_roush.pdfbox.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**

# Keep ML Kit Text Recognition JNI & Vision entrypoints
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**

# Strip verbose and debug logs in release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
