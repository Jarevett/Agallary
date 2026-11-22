#!/usr/bin/env bash
# 构建/调试环境模板。复制成 tools/env.sh（已 gitignore，不入库）后按本机路径修改，然后在 Git Bash 里：
#   cp tools/env.example.sh tools/env.sh
#   source tools/env.sh && gradle assembleDebug
# 下面是原开发机（Windows 11 + Git Bash）的路径；tools/baseline-profile.sh 也会 source tools/env.sh。
export JAVA_HOME=/d/Apps/jdk-17
export ANDROID_HOME=/d/Apps/Android/Sdk
export ANDROID_SDK_ROOT=$ANDROID_HOME
export GRADLE_USER_HOME=/d/Apps/.gradle
export PATH="$JAVA_HOME/bin:/d/Apps/gradle-8.9/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
export MSYS_NO_PATHCONV=1   # 防止 adb shell 的 /sdcard 路径被 Git Bash 改写成 C:/Program Files/Git/sdcard
export ADB="$ANDROID_HOME/platform-tools/adb.exe"
# 注意：ANDROID_HOME 是 /d/... 形式，Gradle（Java）认不出，local.properties 里必须另写 sdk.dir=D\:/Apps/Android/Sdk
