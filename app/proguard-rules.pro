# FFmpeg's Java side is reached from native code by name.
-keep class org.bytedeco.javacpp.** { *; }
-keep class org.bytedeco.ffmpeg.** { *; }
-keepattributes *Annotation*,InnerClasses,Signature,EnclosingMethod
-dontwarn org.bytedeco.**
-dontwarn org.osgi.**
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
-dontwarn org.apache.maven.**
-keep class app.frame.ui.MainActivity
-keep class app.frame.media.JobService
-dontobfuscate
-dontwarn org.jetbrains.annotations.**
# LiteRT finds these from native code. The left out parts belong to downloads that Frame does itself.
-keep class com.google.ai.edge.litert.** { *; }
-keep class org.tensorflow.lite.annotations.** { *; }
-dontwarn androidx.lifecycle.**
-dontwarn com.google.common.**
-dontwarn kotlinx.coroutines.**
-dontwarn com.google.ai.edge.litert.**
