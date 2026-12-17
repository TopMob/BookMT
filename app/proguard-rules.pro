# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# JNI reads these Kotlin configuration properties by name.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class ai.onnxruntime.** { *; }
# sherpa-onnx JNI resolves invoke([F)Ljava/lang/Integer; via GetMethodID on the callback.
-keep class com.TopMob.bookmt.data.tts.SherpaCancelCallback {
    public java.lang.Integer invoke(float[]);
}

# PDFBox-Android (offline PDF metadata, outline, text extraction, password decryption)
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
# Only the unused public-key handler and provider in PDFBox reference these optional types.
-dontwarn org.bouncycastle.**
-dontwarn org.spongycastle.**
-dontwarn com.gemalto.**
-dontnote sun.java2d.cmm.kcms.KcmsServiceProvider
