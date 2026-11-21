plugins {
    id("com.android.application") version "8.7.3" apply false
    // avif-coder 的二进制元数据要求 Kotlin >= 2.3.0，与本机 AvifViewer 工程保持一致
    id("org.jetbrains.kotlin.android") version "2.3.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.0" apply false
}
