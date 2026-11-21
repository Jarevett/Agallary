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

    defaultConfig {
        applicationId = "com.agallary"
        minSdk = 29
        targetSdk = 35
        versionCode = 4
        versionName = "1.3.0"

        // 模拟器是 x86_64，真机是 arm64；正式包只保留 arm64 由 release 变体覆盖
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        resourceConfigurations += listOf("zh", "en")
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

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android.txt"),
                "proguard-rules.pro"
            )
            ndk { abiFilters.clear(); abiFilters += "arm64-v8a" }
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
            ndk { abiFilters.clear(); abiFilters += "x86_64" }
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
        jniLibs { useLegacyPackaging = true }
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.kotlin_module"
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

// Compose 编译器稳定性报告：按需打开（gradle assembleDebug -PcomposeReports），平时不拖慢构建
if (providers.gradleProperty("composeReports").isPresent) {
    composeCompiler {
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
    implementation("androidx.compose.material:material-icons-extended")
    // 安装时按 Baseline Profile 预编译热点代码（Compose 已间接依赖 1.3.1，这里显式声明同版本）
    implementation("androidx.profileinstaller:profileinstaller:1.3.1")
    // 毛玻璃：Haze 1.1.1 是最后一个精确依赖 compose-ui 1.7.5（= BOM 2024.10.01）的版本；
    // 1.3–1.5 会把 ui 抬到 1.7.7/1.7.8 并拉高 core/activity，1.6+ 基于 Compose 1.8
    implementation("dev.chrisbanes.haze:haze:1.1.1")

    // 分页：时间流 / 文件夹 / 相簿 / 搜索共用一套 keyset 分页
    implementation("androidx.paging:paging-runtime-ktx:3.3.2")
    implementation("androidx.paging:paging-compose:3.3.2")

    // 缩略图：内存 + 磁盘两级缓存
    implementation("io.coil-kt:coil-compose:2.7.0")

    // 视频 / 音频播放
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    // FFmpeg 软解兜底（VVC / AVS3 / 冷门容器），仅 arm64 真机生效
    implementation(files("libs/nextlib-media3ext-1.11.1-vvc.aar"))

    implementation("androidx.datastore:datastore-preferences:1.2.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // 隐藏相册解锁：生物识别，失败回落应用 PIN
    implementation("androidx.biometric:biometric:1.1.0")

    // 图片软解：AVIF / HEIC / JXL / TIFF / SVG
    implementation("io.github.awxkee:avif-coder:3.0.0")
    implementation("io.github.awxkee:jxl-coder:2.4.0.5")
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation("mil.nga:tiff:3.0.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.compose.ui:ui-tooling-preview")

    testImplementation("junit:junit:4.13.2")
}
