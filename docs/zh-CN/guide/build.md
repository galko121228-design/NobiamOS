# 从源码构建 Nobiam Hub

## 前置要求

- Git 与 JDK 21。
- Android SDK Platform 36、Build Tools 36.0.0、NDK 28.2.13676358 和 CMake 3.22.1。
- 用于测试的 ARM64 Android 9+ 设备，并安装官方 Minecraft。

## 获取源码并构建

```bash
git clone --recurse-submodules https://github.com/galko121228-design/NobiamHub.git
cd NobiamHub
```

如果已克隆仓库，请运行 `git submodule update --init --recursive`。源码 ZIP 不包含子模块。运行 `sh scripts/fetch-native-deps.sh`（Windows 使用 Git Bash）从 GitHub 下载指定版本的 `libHttpClient` 和 `preloader-android`。构建前按 `preloader_patch_pl_runtime/README.txt` 应用 Preloader 补丁；Android CI 会自动完成此步骤。

Gradle 需要 `app/google-services.json`。发布时请使用自己的 Firebase 配置；本地测试可参考 `.github/workflows/android.yml` 中的占位配置。

```bash
./gradlew assembleDebug
```

Windows 下运行 `gradlew.bat assembleDebug`。发布前请使用 Nobiam Hub 发布签名密钥，并在真机测试导入、启动和升级。
