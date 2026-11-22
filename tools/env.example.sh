#!/usr/bin/env bash
# 构建/调试环境模板。复制成 tools/env.sh（已 gitignore，不入库）后按本机路径修改，然后在 Git Bash 里：
#   cp tools/env.example.sh tools/env.sh
#   source tools/env.sh && gradle assembleDebug
# 下面是原开发机（Windows 11 + Git Bash）的路径；tools/baseline-profile.sh 也会 source tools/env.sh。
#
# 注意：交给 Java/Gradle/.bat 读的变量一律写成 D:/... 形式，不要写 /d/...。
# 因为下面设了 MSYS_NO_PATHCONV=1，Git Bash 不再自动转换路径，Java 会把 /d/Apps/.gradle
# 解析成「当前盘符根目录下的 d\Apps\.gradle」，即 D:\d\Apps\.gradle，凭空多出一份 Gradle 缓存
# （2026-11-22 发现过 2.5 GB 的重复缓存）。只有 PATH 里的条目给 bash 自己用，才写 /d/...。
export JAVA_HOME=D:/Apps/jdk-17
export ANDROID_HOME=D:/Apps/Android/Sdk
export ANDROID_SDK_ROOT=$ANDROID_HOME
export GRADLE_USER_HOME=D:/Apps/.gradle
export PATH="/d/Apps/jdk-17/bin:/d/Apps/gradle-8.9/bin:/d/Apps/Android/Sdk/platform-tools:/d/Apps/Android/Sdk/emulator:$PATH"
export MSYS_NO_PATHCONV=1   # 防止 adb shell 的 /sdcard 路径被 Git Bash 改写成 C:/Program Files/Git/sdcard
export ADB="D:/Apps/Android/Sdk/platform-tools/adb.exe"
# local.properties 里仍建议写 sdk.dir=D\:/Apps/Android/Sdk（不依赖环境变量，PowerShell 和 IDE 里也能构建）
