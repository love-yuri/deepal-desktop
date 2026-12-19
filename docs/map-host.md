# 中屏导航窗口（MapHost）

## 结论

| 安装方式 | `MapHost::embedded()` | 中屏表现 |
| --- | --- | --- |
| 车机经安装器或 `adb install` 安装 | 固件拒绝启动到副显示器时为 `false` | Android 仅显示导航启动入口，点击后以独立任务打开；离线预览只用于 Windows |
| 平台签名的系统应用，持有 `INJECT_EVENTS` 与 `INTERNAL_SYSTEM_WINDOW` | 可能为 `true` | 导航界面运行在本应用创建的虚拟显示器上，画面落在中屏矩形，触摸原样转发 |

实现不预先判定安装包有没有权限，而是每次进程启动时创建虚拟显示器并请车机系统裁决（公开接口 `ActivityManager.isActivityStartAllowedOnDisplay`，与真实启动走同一处校验）。被拒绝就释放全部资源，本进程内不再尝试，只留显式外部启动入口，不伪装内嵌。

对已分析的原厂导航，按其清单和 AOSP 14 的权限规则，预计普通安装会被拒绝。其他高德版本的清单和车机固件可能不同，最终由系统裁决。平台签名路径同样未经实车验证，没有可用的平台证书。

## 调查到的事实

- 车机：深蓝 L06（WUTONG C518），MediaTek MT8678，Android 14 / API 34，2560×1440，逻辑密度 160 dpi。来源 `../vulkan.md`。
- 原厂导航：`apks/地图导航.apk` 的包名是 `com.tinnove.wecarnavi`（2075.612.8.jz），基于百度 MapAuto SDK 引擎，**不是高德**。入口 `com.tinnove.wecarnavi.main.MainActivity`，`singleTask`、`sensorLandscape`、`persistent` 系统应用，未声明 `android:allowEmbedded`。
- 原厂桌面：`apks/_analysis/manifest.xml` 中 `com.tinnove.launcher` 使用 `android.uid.system`，持有 `INJECT_EVENTS`、`MANAGE_ACTIVITY_STACKS`、`INTERNAL_SYSTEM_WINDOW`。它之所以能把应用放进自己的窗口，靠的是平台签名。
- `deepal-toolbox` 同样依靠本机 ADB 或 Shizuku 取得 shell 权限，不需要 ROOT。

## 平台约束（AOSP android-14.0.0_r1）

1. **启动到副显示器**。`ActivityTaskSupervisor.isCallerAllowedToLaunchOnDisplay`：调用方持有 `INTERNAL_SYSTEM_WINDOW` 时放行；否则虚拟显示器属于"非受信"，要求目标 Activity 声明 `FLAG_ALLOW_EMBEDDED`（`android:allowEmbedded`），并且调用方持有 `ACTIVITY_EMBEDDING` 或已在该显示器上有窗口。不满足时启动被中止。公开接口 `ActivityManager.isActivityStartAllowedOnDisplay` 走的是同一处校验，代码用它做权威检查。
2. **触摸注入**。`InputManagerService.injectInputEventToTarget` 直接要求调用方（或其插桩来源）持有 `INJECT_EVENTS`，没有针对调用方自建虚拟显示器的豁免。`Instrumentation.sendPointerSync` 把目标限定为本应用 uid 的窗口，不能代替。
3. **权限保护级别**（`core/res/AndroidManifest.xml`）：

   | 权限 | 级别 | 普通安装能否取得 |
   | --- | --- | --- |
   | `INJECT_EVENTS` | `signature` | 否 |
   | `INTERNAL_SYSTEM_WINDOW` | `signature\|module` | 否，特权允许清单也不行 |
   | `ACTIVITY_EMBEDDING` | `signature\|privileged` | 否 |
   | `ADD_TRUSTED_DISPLAY` | `signature\|role` | 否 |
   | `CAPTURE_VIDEO_OUTPUT` | `signature` | 否 |

4. **非受信虚拟显示器**：输入法回退到别的显示器（`DisplayContent.getImePolicy`），没有系统装饰，启动任务时不会自动置顶（`TaskDisplayArea.positionChildAt`）。导航在其中的界面能否保持 resumed 没有从源码片段得到确认，列入待实车验证。
5. **NativeActivity 的输入模型**。`takeSurface`、`takeInputQueue` 之后主 Surface 与输入队列都归原生；`ViewRootImpl` 先把事件交给原生输入队列，原生报告已处理后视图层才可能收到。所以 Kotlin 不能靠主窗口里的视图接触摸，桌面自建的附属窗口才行。
6. **附属窗口**。通过 `WindowManager.addView` 创建的窗口默认没有硬件加速（`ViewRootImpl.enableHardwareAcceleration` 只认 `FLAG_HARDWARE_ACCELERATED`），必须显式声明，否则 `TextureView` 永远拿不到表面。

## 实现

```text
Deck::layout_children ──布局变化──▶ MapHost::place ──仅变化时──▶ DesktopActivity.placeMap ──主线程──▶ MapHost.kt
Cockpit::tick ──每秒──▶ Deck::tick ──▶ MapHost::embedded ◀──setMapEmbedded── MapHost.kt
"@map" 命令   ────────▶ MapHost::launch ──▶ DesktopActivity.launchMap ──▶ MapHost.launch
```

- `src/shell/deck.cppm`：将导航卡片布局按 `render_scale()` 转成物理像素，避开顶部拖柄，拖动、布局动画和模态浮层期间隐藏宿主。
- `src/services/map_host.cppm`：导出 `deepal.map_host`，缓存最近一次布局，只有区域或可见性变化时才跨 JNI。`showing` 是原子量，原生线程只读。Windows 上三个方法都是安全空实现。
- `android/kotlin/MapHost.kt`：只承载画面，不绘制控件。
  - 附属窗口类型 `TYPE_APPLICATION_PANEL`，挂在主窗口 token 上，`TRANSLUCENT` 且带 `FLAG_HARDWARE_ACCELERATED`。窗口只有一个 `TextureView`，其 `Surface` 交给 `DisplayManager.createVirtualDisplay`（`PUBLIC | OWN_CONTENT_ONLY | PRESENTATION`）。创建后先请系统裁决 `isActivityStartAllowedOnDisplay`，通过才用公开的 `ActivityOptions.setLaunchDisplayId` 请求在指定显示器启动导航；被拒则立即释放。
  - 附属窗口在导航出画之前保持近乎透明并带 `FLAG_NOT_TOUCHABLE`，不会吞掉中屏的触摸。
  - 圆角用 `TextureView.setClipToOutline` 裁剪，半径按 `42 × 内容宽度 / 2560` 换算为物理像素。
  - 坐标即 C++ 传来的物理像素，顶部 64 像素拖柄区不在窗口内，仍由原生处理。
- `android/kotlin/DesktopActivity.kt`：准备 `YURI_FILES_DIR` 与 `assets/resources`，加载原生库后调用 `VehicleData.start`，`onStart`、`onStop`、`onDestroy` 转给 `MapHost`。

状态与生命周期：

| 事件 | 行为 |
| --- | --- |
| `place(visible=false)`（拖动、弹层、收起、过渡动画） | 附属窗口设为 `INVISIBLE` 并加 `FLAG_NOT_TOUCHABLE`，触摸交还主窗口；虚拟显示器与导航任务保持不变，`embedded()` 也不变，面板不会在两种外观之间闪动 |
| `place` 区域变化 | `updateViewLayout` 后 `VirtualDisplay.resize`，导航按分屏跟随 |
| `onStop` / `onStart` | 同上隐藏；回前台按最近一次请求恢复 |
| 导航应用候选 | 依次 `com.autonavi.amapauto`、`com.autonavi.minimap`、`com.tinnove.wecarnavi`；提供的原厂导航 APK 对应第三个，车上安装情况待核对 |
| `launch()` | 结束内嵌会话，导航任务回到主显示器后以独立任务全屏打开 |
| 失败 | 缺应用、创建失败、系统拒绝在该显示器启动、启动异常、10 秒内没有非黑画面，均记录到 `logcat -s MapHost` 并在本进程内不再尝试；会话已经出画时 `embedded()` 才会从 `true` 变回 `false` |

"已出画"不以纹理更新回调为准，而是每 500 毫秒对 `TextureView.getBitmap(8, 8)` 采样，出现非黑像素才算；出画后每秒采样一次，连续 3 次全黑视为导航离开，恢复外部启动入口。单次进程最多拉起 3 次，外部启动或导航离开后 15 秒内不重新内嵌，避免循环拉起。

触摸：附属窗口收到的 `MotionEvent` 复制后经 `InputEvent.setDisplayId` 与 `InputManager.injectInputEvent` 转到导航所在的显示器，只发往那一个显示器。两者都是隐藏接口，且要求 `INJECT_EVENTS`；拿不到时中屏只能查看，点一下转独立窗口。

## 所需权限与 queries

| 项 | 普通安装 | 平台签名构建 |
| --- | --- | --- |
| `<queries>` 三个导航包 | 必须，否则 `getLaunchIntentForPackage` 返回空 | 必须 |
| `android.permission.INJECT_EVENTS` | 清单里已声明，但不会被授予，没有作用 | 必须，触摸转发的前提 |
| `android.permission.INTERNAL_SYSTEM_WINDOW` | 无需声明 | 必须，否则只能嵌入声明了 `allowEmbedded` 的界面 |
| `android.permission.ADD_TRUSTED_DISPLAY` | 无需声明 | 可选，让显示器受信（输入法留在该屏、任务可置顶） |

普通启动不需要任何运行时权限，代码也不申请。

## 限制与待验证项

- 平台签名路径没有实车验证，车机平台证书不在手上。
- 每次进程启动都会短暂创建一个虚拟显示器再释放，供系统裁决。原厂导航、桌面等组件若监听显示器变化可能被触发，未实测；需要时可用持久化标记记住被拒绝的结果。
- 隐藏接口是否对平台签名应用放行取决于系统的隐藏 API 策略，未验证。
- 导航入口固定 `sensorLandscape`，中屏矩形接近竖向时的显示效果未知，可能被系统加黑边。
- 非受信显示器上输入法回退到主显示器，导航内搜索框可能弹不出键盘。
- 原厂桌面与导航都集成了 `com.tinnove.windowarbitration.sdk`，厂商窗口仲裁是否会把导航拉回主屏未知。
- 车机没有连接到开发机，上面的结论来自本地 APK 解析与 AOSP 源码，没有 `dumpsys` 实测。
- 黑帧采样是启发式的：导航自身显示纯黑画面超过 3 秒会被误判为离开。

## 未采用的路径

- **MediaProjection**：只镜像整个主屏，不能交互。
- **`ActivityOptions.setLaunchBounds` 自由窗口**：公开接口，但依赖车机启用 freeform，窗口永远盖在桌面上、无法随拖动隐藏，未验证，未启用。
- **导航应用自带的 `PresentationService`**：清单中存在，是否会把地图投到副屏未知。

## 实车验收步骤

只读命令，车辆静止并挂 P 挡时执行；车机 ADB Shell 可能要求厂商调试口令。

```sh
adb shell pm list packages | grep -E 'wecarnavi|autonavi'
adb shell pm list features | grep -iE 'freeform|secondary_displays'
adb shell dumpsys activity activities | grep -E '^Display #|ResumedActivity|topResumedActivity'
adb logcat -s MapHost
```

普通安装应看到 `系统不允许在中屏启动导航，改用外部启动入口`，中屏显示启动入口，点击后全屏进入导航；切换 2:1、1:2、换位、回三分屏、回桌面都不应重复拉起导航，中屏触摸不应被透明窗口吞掉。若车机固件放行了启动，再继续检查导航任务所在显示器、触摸转发与黑帧日志；此时没有 `INJECT_EVENTS` 的安装包只能查看，点一下转独立窗口。
