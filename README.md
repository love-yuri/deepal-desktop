# 深蓝 L06 车机桌面
> 参考小米车机基于[yuri-ui](https://github.com/love-yuri/pixel-journey.git)实现的深蓝l06车机桌面

| 桌面内容 | 数据来源 |
| --- | --- |
| 车速、限速与智驾状态 | Android Car 的 `CarPropertyManager` |
| 挡位、续航、电量与空调 | 深蓝虚拟车服务 |
| 周边车辆、车道线与信号灯 | 通过 DDS 订阅车机的环境感知数据 |
| 导航与预计到达电量 | 高德地图提供路线和剩余里程，桌面结合当前电量与聚合服务的行程电耗估算到达电量 |
| 音乐与播放控制 | Android 媒体会话（`MediaSession`） |

Android 只显示实车数据，未授权或缺少数据时显示不可用。Windows 预览版默认使用模拟 SR 数据。

[安装到车机](#install) · [车辆 API 与计算公式](docs/vehicle-api.md) · [构建项目](#build) · [Android 本地依赖](#android-files)

## 免责声明

本项目仅用于学习和研究我开发的 UI 框架 [yuri-ui](https://github.com/love-yuri/pixel-journey)。项目的所有功能均未对车辆原厂系统、软件或硬件作任何修改。

本项目使用的高德地图车机版来自网络，相关权利归原权利人所有。如有侵权，请联系我删除。

## 界面预览

**三分屏**　左侧显示周边路况，中间显示高德导航，右侧控制音乐播放。

![三分屏桌面，依次显示 SR 车辆感知、高德车道级导航和 QQ 音乐](docs/images/desktop-split.png)

**全屏 SR**　展开感知画面后，仍可查看顶部车况、调节空调和切换应用。

![全屏 SR 展示深蓝 L06 自车、周边车辆、车道线和路口导向箭头](docs/images/sr-fullscreen.png)

查看[功能清单](docs/features.md)，了解已实现的功能和待开发项的优先级。

<a name="install"></a>

## 安装

1. **在安卓手机上安装工具箱**。从 [深蓝 L06 工具箱最新版本](https://github.com/yukiryo/deepal-toolbox/releases/latest) 下载并安装 `deepal-l06-toolbox-版本号.apk`。车机无需预装工具箱。
2. **连接车机**。开启手机个人热点，让车机连接该热点。在手机工具箱的「连接」页搜索并选择车机。如果车机弹出调试授权提示，确认是自己的手机后允许连接。
3. **推送桌面 APK**。用手机下载 [本项目 Releases](https://github.com/love-yuri/deepal-desktop/releases) 中最新版的桌面 APK。在工具箱的「安装」页选择刚下载的 APK，推送到车机并等待安装完成。

<a name="build"></a>

## 构建

安装 CMake 4.0+ 和 Ninja。首次克隆后，在仓库根目录初始化子模块。

```sh
git submodule update --init --recursive
```

SR 渲染依赖 Pixel Journey 的 `yuri.graphics.scene` 和 `yuri.graphics.gltf` 模块。只克隆本仓库时，Android 默认构建普通版，使用车机已安装的地图。

| 构建条件 | 在 Windows 上执行 | 输出文件 |
| --- | --- | --- |
| Windows 预览版 | `build-win.bat` | `output/windows/deepal-desktop.exe` |
| 缺少 `deepal-amap/merge.py` | `build-android.bat` | `output/android/deepal-desktop.apk` |
| 存在 `deepal-amap/merge.py` | `build-android.bat` | `output/android/deepal-desktop-amap.apk` |
| 强制构建普通版 | `build-android.bat -no-amap` 或 `--no-amap` | `output/android/deepal-desktop.apk` |

### 一键打包

在 Windows 上准备好下方两套工具链、Python 3.10+ 和 [高德与 CarLink 依赖](#android-files)，双击 `tools\release.bat`，或在仓库根目录运行以下命令。

```powershell
.\tools\release.bat
```

构建成功后，`output/release/` 下会生成以下文件。

| 文件 | 内容 |
| --- | --- |
| `deepal-desktop-amap.apk` | Android 完整版，内置高德地图和 CarLink |
| `deepal-desktop.apk` | Android 普通版，使用车机已安装的地图 |
| `deepal-desktop-windows-x64.zip` | Windows x64 预览版，包含资源、依赖 DLL 和 MSVC 运行时，解压后运行 `deepal-desktop.exe` |
| `release-note.md` | 下载说明和上次 GitHub Release 发布后至当前的最近 20 条提交 |

脚本只在本地打包。两份 APK 沿用 `build-android.bat` 的签名配置，默认使用本机的 `~/.android/debug.keystore`。如需覆盖安装，请保留原签名密钥。

私有仓库可设置 `GH_TOKEN` 或 `GITHUB_TOKEN` 读取发布时间。无法查询 GitHub Releases 时，脚本会同步远端标签，改用当前分支最近的标签作为起点。首次发布或没有可用标签时，列出当前分支最近 20 条提交。

### Windows 预览

安装 Visual Studio 的「使用 C++ 的桌面开发」工作负载和 vcpkg，无需准备车机文件。启动前设置 `DEEPAL_SR_UNAVAILABLE=1` 可预览感知不可用状态。

### Android 工具链

准备 JDK 17+、NDK r30+、SDK Platform 34+ 和 Build Tools 34+。可用 `JAVA_HOME`、`ANDROID_HOME`、`ANDROID_NDK_HOME` 指定路径。首次构建会下载原生依赖和 Kotlin 编译器。

<a name="android-files"></a>

### Android 本地依赖

**车辆感知**　两种 arm64 版本共用仓库内的 [libddsc.so](android/third_party/dds/arm64-v8a/libddsc.so)，无需另行提取。该库来自深蓝 L06 原厂导航 2075.612.8.jz（`com.tinnove.wecarnavi`），构建时校验 SHA-256。

**可选的高德与 CarLink**　将独立仓库 `deepal-amap` 克隆到项目根目录，按其 README 准备依赖。检测到合并脚本后，构建会先校验输入文件。文件缺失或损坏时会报错，可用 `-no-amap` 跳过合并。

### Linux 构建与安装

运行 `./build-android.sh` 构建并通过 ADB 覆盖安装。版本选择规则与 Windows 相同，支持 `-no-amap` 和 `--no-amap`。连接多台设备时，请先设置 `ANDROID_SERIAL`。

---

本项目采用 [MIT + NO CLAUDE License (MITNC-1.0)](LICENSE)。许可证第 2 条将 Anthropic、其关联方及为其利益运行的 Claude、Claude Code 等系统排除在授权范围外。第三方组件沿用各自的许可证。
