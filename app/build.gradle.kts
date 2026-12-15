import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 签名口令不入库：依次读 Gradle 属性（-P 或 ~/.gradle/gradle.properties）、环境变量、local.properties（已 gitignore）
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun secret(name: String): String? =
    providers.gradleProperty(name).orNull ?: System.getenv(name) ?: localProps.getProperty(name)
val releaseKeystore = rootProject.file("keystore/agallary-release.jks")
// 签名文件或口令缺失时（干净检出、CI），正式包不签名；assembleDebug 完全不依赖它们
val hasReleaseSigning = releaseKeystore.exists() && secret("AGALLARY_STORE_PW") != null

android {
    namespace = "com.agallary"
    compileSdk = 36
    // 与 tools/native 下原生库构建脚本同一个 NDK；不写时 AGP 8.7.3 去找未安装的 27.0.x，
    // stripReleaseDebugSymbols 会跳过全部 .so（libffdemux.so 带着符号表进包）
    ndkVersion = "27.1.12297006"

    defaultConfig {
        applicationId = "com.agallary"
        minSdk = 29
        targetSdk = 35
        versionCode = 39
        versionName = "2.4.4"

        // ABI 不在 defaultConfig 里设：buildType 的 abiFilters 与 defaultConfig 的是"并集"，
        // 在这里写两种 ABI 后 release 里 clear() 也去不掉 x86_64（1.3.0 正式包因此多带了 ~10MB x86_64 库）。
        // 各 buildType 自己声明：debug 两种都要（真机 + 模拟器），release 只 arm64，benchmark 只 x86_64。
        // 定义"默认开日志"：debug/benchmark/profiling 为 true（性能脚本靠 benchmark 包的 logcat 取数），release 为 false
        buildConfigField("boolean", "LOG_DEFAULT", "true")
        resourceConfigurations += listOf("zh", "en", "fr", "ru", "es", "ar", "de", "ja", "ko", "pt")
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = secret("AGALLARY_STORE_PW")
                keyAlias = secret("AGALLARY_KEY_ALIAS") ?: "agallary"
                keyPassword = secret("AGALLARY_KEY_PW") ?: secret("AGALLARY_STORE_PW")
            }
        }
    }

    flavorDimensions += "edition"
    productFlavors {
        // full：含纯离线端侧 AI 引擎（OCR + 多标签场景分类影集 + AI 强力搜索），总包体严格 <= 100 MB
        create("full") {
            dimension = "edition"
            buildConfigField("boolean", "ENABLE_AI", "true")
            buildConfigField("String", "EDITION", "\"full\"")
        }
        // lite：不含任何 AI 模型、运行时与界面控件，保持极致精简
        create("lite") {
            dimension = "edition"
            buildConfigField("boolean", "ENABLE_AI", "false")
            buildConfigField("String", "EDITION", "\"lite\"")
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isMinifyEnabled = false
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
            // -optimize 版本：proguard-android.txt 里有 -dontoptimize，R8 只收缩/混淆，不内联、不合并类。
            // 之前所有性能数字都是在未优化的字节码上测的
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            ndk { abiFilters += "arm64-v8a" }
            // 正式版默认不写日志（设置里的「调试日志」可以打开）
            buildConfigField("boolean", "LOG_DEFAULT", "false")
        }
        // 性能测量包：与 release 同样的 R8/资源压缩、不可调试，但用 debug 签名、只打 x86_64，
        // 可以直接装到模拟器上跑 gfxinfo（debug 包的帧耗时被可调试 + 无 R8 放大，不能当结论）。
        // -PbenchVariant=a 时包名变成 com.agallary.benchmark.a：新旧两版可以并排装在同一台机器上交替测（A/B）
        create("benchmark") {
            initWith(getByName("release"))
            applicationIdSuffix = ".benchmark" +
                (providers.gradleProperty("benchVariant").orNull?.let { ".$it" } ?: "")
            versionNameSuffix = "-benchmark"
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            matchingFallbacks += listOf("release")
            // initWith(release) 带来了 arm64：这里必须 clear()，只留模拟器用的 x86_64
            ndk { abiFilters.clear(); abiFilters += "x86_64" }
            buildConfigField("boolean", "LOG_DEFAULT", "true")
        }
        // 采集 Baseline Profile 用：与 benchmark 相同但不混淆，采到的规则是源码类名，
        // 打 release/benchmark 包时由 R8 按混淆映射改写（见 tools/baseline-profile.sh）
        create("profiling") {
            initWith(getByName("benchmark"))
            applicationIdSuffix = ".profiling"
            versionNameSuffix = "-profiling"
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        // .so 不压缩、安装时不解压，直接从 APK 里 mmap（extractNativeLibs=false）。
        // 取舍（arm64，见 tmp/20261121-verify/10-optimise/VERIFY.md 的体积表）：APK 文件变大约 16MB，
        // 但装机后不再在 /data/app/.../lib 再存一份解压的 ~30MB 原生库——装机占用是长期的，侧载文件是一次性的。
        // 注意：jxl-coder 自带的 libjxl*/libbrotli* 只有 4KB 对齐，16KB 页的设备上两种打包方式都加载不了。
        jniLibs { useLegacyPackaging = false }
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/**/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/**/NOTICE*",
                "META-INF/androidx/**",
                "META-INF/*.kotlin_module",
                "META-INF/*.version",
                "META-INF/versions/9/previous-compilation-data.bin",
                "DebugProbesKt.bin",
                // 应用不联网：公共后缀库永远不会被读到
                "okhttp3/internal/publicsuffix/publicsuffixes.gz",
                // 只有 kotlin-reflect 读这些元数据，本应用不用反射
                "**/*.kotlin_builtins"
            )
        }
    }

    lint {
        abortOnError = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose_compiler_config.conf"))
    // Compose 编译器稳定性报告：按需打开（gradle assembleDebug -PcomposeReports），平时不拖慢构建
    if (providers.gradleProperty("composeReports").isPresent) {
        reportsDestination = layout.buildDirectory.dir("compose_compiler")
        metricsDestination = layout.buildDirectory.dir("compose_compiler")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    // 2.0.0：仅保留核心图标，非核心图标统一收敛至 com.agallary.ui.icons.AppIcons
    implementation("androidx.compose.material:material-icons-core")
    // 安装时按 Baseline Profile 预编译热点代码（Compose 已间接依赖 1.3.1，这里显式声明同版本）
    implementation("androidx.profileinstaller:profileinstaller:1.3.1")
    // 毛玻璃：Haze 1.1.1 是最后一个精确依赖 compose-ui 1.7.5（= BOM 2024.10.01）的版本；
    // 1.3–1.5 会把 ui 抬到 1.7.7/1.7.8 并拉高 core/activity，1.6+ 基于 Compose 1.8
    implementation("dev.chrisbanes.haze:haze:1.1.1")

    // 分页：时间流 / 文件夹 / 相簿 / 搜索共用一套 keyset 分页（纯 Compose，排除未用的 recyclerview 传递依赖）
    implementation("androidx.paging:paging-runtime-ktx:3.3.2") {
        exclude(group = "androidx.recyclerview")
    }
    implementation("androidx.paging:paging-compose:3.3.2")

    // 缩略图：Coil 3.0.4 纯离线内核（零 OkHttp，精确匹配 Compose 1.7 + Haze 1.1.1）
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")

    // 视频 / 音频播放（2.0.0：用自研轻量 VideoSurfaceContainer + Compose 字幕替代 media3-ui + recyclerview）
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    // FFmpeg 软解兜底（VVC / AVS3 / 冷门容器），仅 arm64 真机生效
    implementation(files("libs/nextlib-media3ext-1.11.1-vvc.aar"))

    implementation("androidx.datastore:datastore-preferences:1.2.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // 图片软解：AVIF（2.0.0 直调 16KB libdav1d + libhdrjni，移除 8.97MB avif-coder）
    // / JXL（2.0.0 自建 16KB 纯解码器 libjxljni.so，移除 4.70MB 4KB 对齐 jxl-coder）/ SVG
    implementation("com.caverock:androidsvg-aar:1.4")

    // 2.4.0 端侧纯离线 AI 运行时（仅 full 风味，16KB 对齐、零 Play 服务/零网络权限；lite 风味零依赖）
    "fullImplementation"("com.microsoft.onnxruntime:onnxruntime-android:1.21.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.compose.ui:ui-tooling-preview")

    testImplementation("junit:junit:4.13.2")
}
