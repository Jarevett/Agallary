# ---- 本项目 ProGuard 规则 ----
# 解码器通过 JNI 调用原生库，类名/方法名不能被混淆
-keep class com.radzivon.bartoshyk.avif.coder.** { *; }
-keep class io.github.awxkee.** { *; }
-keep class com.agallary.decode.** { *; }
-keep class com.agallary.format.** { *; }
-keepclassmembers class * {
    native <methods>;
}

# Media3 / ExoPlayer
-dontwarn androidx.media3.**
-keep class androidx.media3.** { *; }

# Coil
-dontwarn coil.**
-keep class coil.** { *; }

# Kotlin 协程
-dontwarn kotlinx.coroutines.**

# 保留行号，崩溃栈可读
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
