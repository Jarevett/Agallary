# ---- 本项目 ProGuard 规则 ----
#
# 原则：只保留"原生代码按名字找"的类/方法，其余交给 R8 收缩、混淆、优化。
# Media3 / Coil / NextLib 自带 consumer 规则。以前整包 -keep androidx.media3.** / coil.** /
# com.agallary.decode.** / com.agallary.format.**，R8 一行都删不掉（约 1.9MB dex，包括没人调用的诊断类）。
# 下面的名字来自对 lib*.so 的字符串扫描（JNI FindClass / GetMethodID 用到的类名与成员名），
# 并在 R8 的 mapping.txt 里逐个核对过名字没变（见 tmp/20261121-verify/10-optimise/VERIFY.md）。

# 带 native 方法的类：类名和 native 方法名都不能变（JNI 符号 Java_<包>_<类>_<方法> 按名字解析），
# 参数/返回值里的类也一并保留。以前只靠 NextLib consumer 文件里的同一条规则兜着，这里写进自己的规则。
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# LibRaw / HDR / JXL / JXR 的 JNI 入口
-keep class com.agallary.decode.RawDecoderNative { *; }
-keep class com.agallary.decode.HdrNativeDecoder { *; }
-keep class com.agallary.decode.JxlNativeDecoder { *; }
-keep class com.agallary.decode.JxrNativeDecoder { *; }

# NextLib（libmedia3ext.so）的 JNI 按名字访问：FfmpegAudioDecoder.growOutputBuffer(SimpleDecoderOutputBuffer, int)、
# VideoDecoderOutputBuffer 的 data / decoderPrivate / init / initForYuvFrame / initForPrivateFrame
-keep class io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioDecoder { *; }
-keep class io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoDecoder { *; }
-keep class androidx.media3.decoder.SimpleDecoderOutputBuffer { *; }
-keep class androidx.media3.decoder.VideoDecoderOutputBuffer { *; }
# FfmpegProgressiveMediaExtractor 自带 @Keep（libffdemux.so 回调它的方法）

# 2.4.0 端侧 AI（ONNX Runtime，仅 full 风味存在；lite 风味无警告）
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

-dontwarn androidx.media3.**
-dontwarn coil.**
-dontwarn coil3.**
-dontwarn kotlinx.coroutines.**

# R8 极致瘦身：类包扁平化 + 放宽访问修饰符促进内联与死代码消除
-repackageclasses ''
-allowaccessmodification

# 保留行号，崩溃栈可读
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
