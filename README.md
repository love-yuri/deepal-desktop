# deepal-desktop

使用 [Pixel Journey](https://github.com/love-yuri/pixel-journey) UI 框架的 C++23 桌面应用骨架。
当前只启动一个 480×320 的 Hello 窗口，窗口中央放置一个 `Hello World` 按钮。

Windows 构建目前用于技术验证，后续目标平台为 Android。Android 默认使用 OpenGL ES 3
后端，Windows 验证构建默认使用 Direct3D 11 后端。

## 环境要求

- CMake 4.0+、Ninja
- Windows：Visual Studio（MSVC 19.38+，含 C++ 桌面开发工作负载）与 vcpkg（Pixel Journey 依赖）
- Android：Android NDK r30+、JDK 17+、Android SDK（Platform 34+ 与 Build Tools 34+）
- 首次构建 Android 时会自动下载并交叉编译 FreeType、libpng、libjpeg-turbo、expat、zlib 与
  Vulkan Headers 到 `build/android-deps/`，并自动下载 Kotlin 编译器 2.2.21（也可通过
  `KOTLINC` 指定已有的 `kotlinc`）

## 构建

### Windows

```bat
build-win.bat
```

产物：`output\windows\deepal-desktop.exe`。分发请保留同目录的 DLL 与 `resources/`，而非仅复制 EXE。

### Android

```bat
build-android.bat
```

产物：`output\android\deepal-desktop.apk`

`build-android.bat` 会调用 `android\build.ps1`，自动完成：

1. 定位 Android SDK / NDK 与 JDK（可通过 `ANDROID_HOME`、`ANDROID_NDK_HOME`、`JAVA_HOME` 指定）
2. 缺少依赖时下载源码并交叉编译第三方静态库到 `build/android-deps/<abi>/install`
3. 使用 CMake + NDK 构建 `libdeepal_desktop.so`
4. 编译 `android/kotlin/` 下的宿主和平台服务为 `classes.dex`，使用 SDK Platform 的 `optional/android.car.jar` 编译桩
5. 使用 aapt2 / d8 / zipalign / apksigner 打包并签名 APK

可通过参数指定 ABI 与 API 级别，例如 `build-android.bat -Abi arm64-v8a -ApiLevel 34`。

## 项目结构

```text
src/main.cpp        应用入口：创建 Hello 窗口与居中按钮
android/            Android 清单、NativeActivity 入口、资源与 build.ps1
android/libcxx/     随仓库提供的 libc++ std 模块源文件（NDK 未内置）
cmake/              Android 工具链/依赖配置与 Pixel Journey 链接配置
docs/style.md       代码风格规范
libs/pixel-journey/ UI 框架（Git 子模块）
build-win.bat       Windows 构建入口
build-android.bat   Android 构建入口
```

## 许可证

本项目使用 [MIT License](LICENSE)。
