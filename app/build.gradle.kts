plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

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
        create("release") {
            storeFile = rootProject.file("keystore/agallary-release.jks")
            storePassword = "agallary2026"
            keyAlias = "agallary"
            keyPassword = "agallary2026"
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
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android.txt"),
                "proguard-rules.pro"
            )
            ndk { abiFilters.clear(); abiFilters += "arm64-v8a" }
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
