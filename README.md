# deepal-desktop
> 设计初稿来自小米车机

基于 [Pixel Journey](https://github.com/love-yuri/pixel-journey) 的深蓝 L06 三分屏桌面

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

Linux 上使用纯 Bash 构建入口：

```sh
./build-android.sh
```

产物：`output\android\deepal-desktop.apk`

Linux 构建入口直接调用 Android SDK / NDK 工具，自动完成：

1. 定位 Android SDK / NDK 与 JDK（可通过 `ANDROID_HOME`、`ANDROID_NDK_HOME`、`JAVA_HOME` 指定）
2. 缺少依赖时下载源码并交叉编译第三方静态库到 `build/android-deps/<abi>/install`
3. 使用 CMake + NDK 构建 `libdeepal_desktop.so`
4. 编译 `android/kotlin/` 下的宿主和平台服务为 `classes.dex`，使用 SDK Platform 的 `optional/android.car.jar` 编译桩
5. 使用 aapt2 / d8 / zipalign / apksigner 打包并签名 APK

默认最低 API 33、目标 API 34。Windows 可通过 `build-android.bat -Abi arm64-v8a -ApiLevel 34`，Linux 可通过 `./build-android.sh -Abi arm64-v8a -ApiLevel 34` 提高原生构建的 API 级别。
Linux 构建成功后会自动使用 `adb install -r` 覆盖安装到唯一连接的设备，并校验设备端 APK 的 SHA-256。连接多个设备时，请先设置 `ANDROID_SERIAL`。

## UI 结构

`MainWindow`（`views/main_window.cppm`）用 Pixel Journey 的 `Layers` 挂载分屏、状态栏、底栏和提示，`Popup` 承载控制面板与分屏菜单。`Deck` 负责分屏几何和回弹动画，车辆、导航、音乐都是独立的 `Component`。`main.cpp` 只登记服务、创建主窗、调用 `init()`，退出时调用 `shutdown()`。

状态按领域拆到服务里（`vehicle_control/`、`services/`），每一项状态单独暴露为一个 `Property`，界面逐项绑定，值没有变化时不通知。平台数据经 `app/native_bridge.cppm` 统一写入属性；通知统一切到 UI 线程。定时任务统一登记到 `app/scheduler.cppm`，业务代码不各自创建线程或定时器。细节见 [架构与线程](docs/architecture.md)。

与车机业务无关的控件（按钮、滑杆、水滴弹层、页码圆点、`ViewBox`、调试截图）在 `libs/pixel-journey` 的 ui 库；车机通用控件（跟随主题和字体缩放的标签、图标、点击反馈）在 `src/ui/controls.cppm`。

## 项目结构

```text
src/main.cpp         应用入口：登记服务 → 创建主窗 → init → run → shutdown
src/app/             组合根、调度器、壳层状态（弹层/浮窗/轻提示）、平台 JNI 宿主、Kotlin 上报桥
src/constants/       设计尺寸、布局、样式令牌、时长与超时
src/vehicle_control/ 车辆状态、空调、智驾原值、座椅服务
src/services/        外观、连接状态、媒体、Wi-Fi、应用、导航宿主、分屏卡片
src/views/           主窗与各面板：分屏、状态栏、底栏、控制面板、空调、Wi-Fi、车辆、音乐、导航、性能、弹层
src/ui/              车机通用控件、主题样式与图片缓存
resources/           独立 PNG 资源，地图预览只用于 Windows
tools/assets/        在项目根运行 node tools/assets/export.mjs 转换图标和图片，需 Chrome
android/             Android 清单、NativeActivity 入口、资源与 Windows 构建脚本
android/kotlin/      系统接入：core/（Workers、Native、Channels、Services）、vehicle/、hvac/、media/、wifi/、status/、seat/、shell/
android/libcxx/      随仓库提供的 libc++ std 模块源文件（NDK 未内置）
cmake/               Android 工具链/依赖配置与 Pixel Journey 链接配置
docs/                架构与线程、车况来源、界面规范、应用和导航宿主等
libs/pixel-journey/  UI 框架（Git 子模块）；代码风格见其 docs/style.md
build-win.bat        Windows 构建入口
build-android.bat    Android 构建入口
build-android.sh     POSIX Shell Android 构建入口
```

## 许可证

本项目使用 [MIT License](LICENSE)。
