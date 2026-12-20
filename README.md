# deepal-desktop

基于 [Pixel Journey](https://github.com/love-yuri/pixel-journey) 的深蓝 L06 三分屏桌面。以 `design/` 中的 2560×1300 原型为基准，内容区高度随可用窗口变化。Android 默认使用 OpenGL ES 3，Windows 预览使用 Direct3D 11。主界面由 C++23 绘制，Kotlin 仅负责系统接入。

- 拖动分隔条切换三屏、2:1、1:2 或全屏；顶部三点支持换位和布局选择，按下期间独占指针，避免拖动被其它事件打断。底栏保留性能监控、导航、音乐、设置、全部应用五个入口，设置当前打开空的设置面板。顶栏左侧依次是头像、挡位、续航与电量、大灯，右侧依次是记录仪、蜂窝网络、Wi-Fi、蓝牙、通知、时间与天气，中间留白分组；续航用发动机图标、里程和 km 单位并排显示，下方绿色细线表示电量，记录仪只保留图标。顶栏选中挡位按 P/R/N/D 使用红/琥珀/蓝/绿语义色与胶囊底，并保留字号和字重差异。Android 跟随系统外观。见 [界面规范](docs/ui-guidelines.md)。
- 点击音效跟随系统触摸提示音配置：Android 通过 `AudioManager.playSoundEffect(FX_KEY_CLICK)` 请求系统音效，由系统按 `Settings.System.SOUND_EFFECTS_ENABLED`、系统流静音和系统音效资源决定是否播放与播放内容，桌面不另设开关、不内置音效文件。按钮、应用格子、页码圆点和未进入拖动的分屏拖柄在点击动作前请求一次；空白遮罩、拖动和禁用控件不播放。Windows 预览不播放。
- 轻点底栏中间第一个仪表图标开关性能浮窗。按住窗口拖动，点右上角关闭。每秒显示桌面实际渲染帧数、平均与最大帧耗时、最近一帧的绘制调用次数、桌面 CPU 占用和桌面进程常驻内存。桌面按需绘制，静止时帧率会降低。CPU 以单核满载为 100%，多线程合计可超过 100%。
- 浮窗单列 `deepal-desktop`、导航和应用卡片的常驻内存（RSS）。已出画卡片约每 5 秒在后台采样一次，按应用包汇总系统可识别的进程。共享页可能重复计入各进程，不能把各行相加当作实际物理内存增量。点击关闭后停止发起采样。
- 顶栏 Wi-Fi 图标打开自绘的 Wi-Fi 面板：读取当前连接与 IP、刷新附近网络、点选网络后用屏幕键盘输入密码并请求连接。Android 侧通过 `WifiManager`、`ConnectivityManager` 与运行时权限接入，扫描/连接结果只取系统回调；Windows 提供设计预览数据。见 [界面规范](docs/ui-guidelines.md#常驻栏与遮罩回归检查)。
- Android 通过原厂虚拟车服务和 Android Car 读取 [车况](docs/vehicle-api.md)。缺少服务、数据或权限时标明不可用，不展示静态车图或假读数。左侧车辆卡片保留与 Windows 一致的四个快捷操作按钮；Android 上未接入车控时只提示不可用。
- 轻点底栏风扇或任一侧温度打开双区空调。左右分别调节主副驾温度，中央显示座舱和风量，下方控制电源、A/C、空气循环和前后除霜。点按后界面先显示目标值，2 秒内未收到车辆读回则回退并提示错误。C518 使用 [VirtualCar 空调接口](docs/vehicle-api.md#空调读写)，普通签名应用的写权限仍待实车验证。**按键可能改变实际空调状态**，仅在驻车时验证，先与仪表核对。未验收前不要设置为默认桌面。
- C518 顶栏从 T-Box 读取蜂窝制式和信号。循环录制状态依赖已授权的本机 ADB 助手读取原厂记录仪状态日志，数据过期或无法读取时显示“未知”。详见[车机数据来源](docs/vehicle-api.md#c518-顶栏)。
- 在全部应用中选择入口，左侧大卡片显示应用，右侧保留车况。导航和应用都由 OpenGL ES 直接采样虚拟屏画面，拖动时跟随卡片缩放，松手后适配新尺寸。普通安装需要授权本机 ADB 来启动应用和转发触摸，平台签名构建可走直接路径。无法内嵌时保留独立打开入口。见 [应用和导航宿主](docs/map-host.md)。
- Windows 用独立演示数据预览车辆、地图和音乐；Android 音乐卡片读取系统媒体会话中正在播放的歌曲，显示歌名、歌手、真实封面、进度与播放状态，播放/暂停、上一首、下一首和拖动进度直接控制当前播放来源。首次使用需允许本应用的“通知使用权”（媒体读取），不可用时卡片提供授权入口；没有活跃会话时显示“打开音乐”，不沿用旧歌曲。Android 不提供随机/循环切换，卡片右下角入口打开已安装的音乐应用，没有匹配项时进入全部应用。原型验收记录见 [早期验收](docs/acceptance.md)。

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

默认最低 API 33、目标 API 34。可通过 `build-android.bat -Abi arm64-v8a -ApiLevel 34` 提高原生构建的 API 级别。

## UI 结构

`Cockpit` 用 Pixel Journey 的 `Layers` 挂载分屏、状态栏、底栏和提示，`Popup` 承载控制面板与分屏菜单。`Deck` 负责分屏几何和回弹动画，车辆、导航、音乐都是独立的 `Component`。主题、车况和控制栏状态通过依赖注入共享，`Property` 绑定控件内容；由框架定时器更新时钟、车况和播放进度。界面按事件整窗绘制，不使用周期性强制刷新。

## 项目结构

```text
src/main.cpp        应用入口与设计宽度设置
src/shell/          座舱合成、手势分屏、顶栏和底栏
src/panels/         车辆、导航、音乐面板
src/services/       车辆快照与地图 JNI 桥
src/ui/             注入的桌面属性、主题样式、DSL 组合控件及图片缓存
resources/          独立 PNG 资源，地图预览只用于 Windows
tools/assets/       在项目根运行 node tools/assets/export.mjs 转换图标和图片，需 Chrome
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
