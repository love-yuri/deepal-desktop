# 导航和应用窗口（MapHost / AppHost）

## 全部应用

`AppHost` 查询 `MAIN` + `LAUNCHER`，按明确的组件标识去重，排除自身、禁用、未导出或没有启动权限的入口。C++ 按页显示系统名称与图标。点击后由 `ActivityViews` 的应用槽位承载所选应用，左侧占两份宽度，右侧为车辆卡片。关闭或点主页恢复此前顺序。只在收到画面后切换为已嵌入；系统不允许时提供“独立打开”。

普通安装通过已授权的本机 ADB 启动常驻 Shell 助手。助手创建受信虚拟屏、启动入口页并注入触摸，桌面持有输出纹理。后续应用自己启动二级页面时仍能留在受信屏。无法创建受信屏时保留“独立打开”。[卡片启动耗时测量](card-startup.md)。

## 结论

| 安装方式 | `MapHost::embedded()`（导航） | 中屏表现 |
| --- | --- | --- |
| 普通安装 + 本机 ADB（默认路径） | 本机 ADB 已授权、触摸助手握手且采样到非黑画面时为 `true` | 应用运行在 Shell 创建的受信虚拟显示器上，画面落在卡片矩形，触摸由 shell 助手注入 |
| 平台签名的系统应用，持有 `INJECT_EVENTS`、`INTERNAL_SYSTEM_WINDOW` 与 `ADD_TRUSTED_DISPLAY` | 可能为 `true` | 保持原有直接启动 + `injectInputEvent` 路径 |
| 普通安装、本机 ADB 不可用 | `false` | 仅显示导航启动入口，点击后以独立任务打开 |

具备上述三项权限时，桌面直接创建受信屏并用 `isActivityStartAllowedOnDisplay` 检查目标。其他情况先请求本机 ADB 授权。两条路径都检查返回的显示器 ID 和 `Display.FLAG_TRUSTED`，并在收到非黑帧后才上报已嵌入。

对已分析的原厂导航，按其清单和 AOSP 14 的权限规则，普通安装直接启动会被拒绝，需要走本机 ADB 路径。其他高德版本的清单和车机固件可能不同，最终由系统裁决。平台签名路径没有平台证书，尚未实车验证。

## 调查到的事实

- 车机：深蓝 L06（WUTONG C518），MediaTek MT8678，Android 14 / API 34，2560×1440，逻辑密度 160 dpi。来源 `../vulkan.md`。
- 原厂导航：`apks/地图导航.apk` 的包名是 `com.tinnove.wecarnavi`（2075.612.8.jz），基于百度 MapAuto SDK 引擎，**不是高德**。入口 `com.tinnove.wecarnavi.main.MainActivity`，`singleTask`、`sensorLandscape`、`persistent` 系统应用，未声明 `android:allowEmbedded`。
- 原厂桌面：`apks/_analysis/manifest.xml` 中 `com.tinnove.launcher` 使用 `android.uid.system`，持有 `INJECT_EVENTS`、`MANAGE_ACTIVITY_STACKS`、`INTERNAL_SYSTEM_WINDOW`。它之所以能把应用放进自己的窗口，靠的是平台签名。
- `deepal-toolbox` 同样依靠本机 ADB 或 Shizuku 取得 shell 权限，不需要 ROOT。

## 平台约束（AOSP android-14.0.0_r1）

1. **启动到副显示器**。`ActivityTaskSupervisor.isCallerAllowedToLaunchOnDisplay`：调用方持有 `INTERNAL_SYSTEM_WINDOW` 时放行；否则在非受信虚拟屏上，要求目标 Activity 声明 `FLAG_ALLOW_EMBEDDED`（`android:allowEmbedded`），并且调用方持有 `ACTIVITY_EMBEDDING` 或已在该显示器上有窗口。不满足时系统可能拒绝启动或将整个任务迁移到主屏。公开接口 `ActivityManager.isActivityStartAllowedOnDisplay` 走的是同一处校验，代码用它做权威检查。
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
5. **NativeActivity 的输入模型**。主窗口使用原生输入队列。Pixel Journey 在单指转鼠标、双指转滚轮前调用 `touch_filter`。通过卡片命中测试的手势由宿主消费，其他事件继续走框架分发。

## 画面和输入

```text
Android Activity → VirtualDisplay → Surface → SurfaceTexture
                                                ↓ 帧通知
Deck → DisplayCard → Image::External → GLES samplerExternalOES → 桌面图层
          ↓
    原生多指事件 → TouchPacket → ShellTouch / 平台授权接口 → 指定 displayId
```

- `src/views/deck.cppm` 以 2560 设计宽度布局。普通卡片虚拟屏使用整张卡片的宽高；原厂导航窄卡（宽度不大于高度）按卡片宽度加 1692px 输出，减掉原厂分屏右边距后内容正好铺满卡片，桌面只绘制左侧卡片宽度，不缩放也不裁剪高度。顶部三点和应用关闭钮叠加在画面上，不占布局高度。卡片内容裁剪到父级 42 单位圆角内，布局动画沿用父级缩放。
- 桌面默认只显示导航面板并让它占满分屏区。从导航卡片起手的三指左滑切到左侧车辆卡片（744）、右侧导航占两格（1728）的布局；三指右滑回到导航全屏。三指手势由卡片触摸过滤先取消当前单指转发，再按平均位移方向识别，阈值 96 设计单位。
- `src/services/display_card.cppm` 在原生事件线程接收带会话令牌的帧通知。每个槽位有独立的 `ASurfaceTexture`，GL 上下文当前有效时才绑定并更新，连续通知合并为一次纹理更新。Android 主线程不触碰 GL。
- `libs/pixel-journey/src/graphics/rhi/gles/` 复用普通图片的四边形、透明度和裁剪，按需用 `GL_OES_EGL_image_external_essl3` 采样，先将左上原点转换到 GL 坐标，再乘生产者提供的纹理矩阵。画面无视频编解码或全帧 CPU 回读。外部纹理程序不可用时，桌面普通绘制仍可工作。
- `android/kotlin/shell/ActivityViews.kt` 在主线程创建脱离 EGL 的 `SurfaceTexture(false)`，将其 `Surface` 交给虚拟屏。虚拟屏使用 `PUBLIC | OWN_CONTENT_ONLY | PRESENTATION | DESTROY_CONTENT_ON_REMOVAL | TRUSTED`。关闭时请求结束副屏任务，避免应用迁回主屏抢占桌面。上下文重建时更换输出面，保留虚拟屏和任务。
- `DisplayCard` 只在布局稳定时接管应用区域内的首指按下，避开四角裁剪区及三点、关闭钮和分隔条的实际触控区。顶部其余位置可直接操作应用。后续手势锁定同一会话，坐标减掉内容和卡片原点后按宽高归一化，Android 按虚拟屏尺寸还原。保留动作索引、指针 ID、压力、大小及时间。触点离开卡片也不会转发给其他应用。弹层、布局变化、切换应用和宿主暂停会取消进行中的手势。
- 在共享输入焦点的系统上，主屏的按下事件可能先让卡片里的应用失焦，转发按下后又恢复焦点，打断点击。`DesktopActivity` 通过 `onTopResumedActivityChanged` 告知桌面是否位于最前。桌面让出焦点、有可交互画面且未打开桌面弹层时，`ActivityViews` 设置 `FLAG_NOT_FOCUSABLE`，主窗仍能接收指针。卡片暂停交互或关闭时恢复主窗可聚焦。打开桌面弹层时按需将桌面自身任务移到前台，让系统返回键关闭弹层。
- `AppHost` 和 `MapHost` 负责启动入口与实际出画状态。平台具备受信显示、启动和注入权限时直接启动并使用 `DisplayTouch`。普通安装复用已握手的助手。用户点选应用后，`Deck` 在卡片展开时按目标宽度启动，动画期间保持固定的虚拟屏尺寸。原生触摸热区和 Android 输入开关在布局稳定后才启用。没有点选时不预建应用虚拟屏。

## 本机 ADB 路径

- 桌面后台预热本机 ADB。选择应用或启动导航槽位时，如果缺少直接创建受信屏所需的权限，就复用已握手的助手或重新连接。
- C518 只直连本机 `[::1]:5555` 和 `127.0.0.1:5555`。APK 内置与深蓝工具箱相同的 L06 默认验证值，安装后无需额外配置。桌面收到厂商验证提示后只提交一次，在同一个 Shell 中核对 UID 并启动助手。助手握手和 Binder 注册成功后才启用卡片。连接失败时保留独立打开入口，不弹出六位配对码输入框。Android 自身的调试授权仍由系统控制。
- 无线调试（如平板）：在系统“无线调试”页点“使用配对码配对设备”，保持该页，把 6 位配对码填入桌面对话框；桌面通过 Nsd 发现配对端口并执行 `adb pair`，随后连接 `_adb-tls-connect._tcp.` 端口。
- `android/kotlin/CardDisplayProvider.kt` 与 `android/kotlin/shell/ShellDisplays.kt` 由 Shell 助手通过 `CardDisplayProvider` 注册 Binder（`CardDisplays.kt` 拆为进程入口与显示助手两部分）。注册要求 `DUMP`、Shell 或 root UID 和一次性令牌。Binder 校验桌面 UID，显示操作仅接受导航与应用两个槽位的创建、启动、改尺寸、更换输出面和释放请求。Surface 通过 Binder 跨进程传递，图像数据不经过 ADB 或触摸连接。C518 另提供无参数的[循环录制状态](vehicle-api.md#c518-顶栏)查询，只返回开、关或未知。
- 启动时助手核对槽位和当前显示器 ID，按桌面所属用户查询公开的 MAIN/LAUNCHER 入口（导航也可使用 INFO），检查导出状态和所需权限。助手自行构造 Intent 和 ActivityOptions，通过 `IActivityTaskManager.startActivityAsUser` 启动。调用方不能传入命令、任意启动参数或用户 ID。接口不可用或系统拒绝时保留独立打开入口。
- 助手校验触摸只能发往自己持有的显示器。旧屏释放后，排队中的尾部事件被丢弃。桌面断开连接时助手释放两个显示器，助手进程死亡时卡片撤下。
- 触摸助手由 `app_process` 以 shell 身份执行，使用回环连接和随机令牌握手。助手按显示器校验多指序列，连接失败时回退至独立打开。再次选择应用会尝试重连。
- 调试用 `adb logcat -s LocalAdb ActivityViews ShellTouch YuriGLES`。


| 事件 | 行为 |
| --- | --- |
| 拖动、换位、吸附、弹层 | 保留画面，暂停应用输入。拖动中按原纹理缩放，布局稳定后只在尺寸变化时调用 `resize` |
| 收起、切回 | 保留任务，隐藏时不为该卡片请求重绘，恢复后消费最新帧 |
| `onStop` / `onStart` | 暂停输入和帧通知，回前台按最近尺寸恢复 |
| 切换应用、关闭或销毁 | 取消进行中的手势，使旧启动回调失效，释放显示器及输出面 |
| 导航候选 | 依次为 `com.autonavi.amapauto`、`com.autonavi.minimap`、`com.tinnove.wecarnavi` |
| 无权限或主动独立打开 | 关闭会话，切换尺寸时不自动拉回 |
| 导航已请求启动后首帧超时、持续黑屏或输出失败 | 前台可见时每个稳定尺寸最多重建一次。仍失败则保留独立打开入口，下次尺寸变化可再次加载 |

启动请求返回后立即检查当前纹理。等待首帧期间由 `SurfaceTexture` 新帧通知触发复核，合并待处理通知，单独保留 10 秒无画面超时。GLES 关闭颜色写入，对外部纹理的 8 × 8 个采样点执行 `GL_ANY_SAMPLES_PASSED` 查询。着色器丢弃全黑点，后续帧仅在查询就绪时读取结果。每张纹理独立等待确认，首帧通过后才显示卡片。出画后每秒至多检测一次，复查期间继续正常绘制，静态非黑画面跳过重复检测。连续三次全黑视为画面丢失，导航额外要求距上次调整尺寸至少 5 秒。尺寸改变或恢复非黑画面时清零计数。非黑采样只能确认画面存在，不能确认应用业务状态。

## 2026-12-20 C518 原厂导航分屏

原厂桌面的左侧导航可见区域约 746 像素宽，右侧由另一窗口覆盖。原厂导航要求横屏，直接使用 960 × 1184 的副屏时，系统把导航限制在 960 × 778，底部留下 406 像素黑边。实测同时调整副屏和自由窗口模式会引发车机 WindowManager 动画异常并冻结触摸，已移除该方案。

仅导航槽位的 `com.tinnove.wecarnavi` 在卡片宽度不大于高度时，让虚拟屏按卡片宽度加原厂分屏右边距 1692px 输出（C518 上中卡为 2652 × 1184）；导航把 `nav_host_main` 右边距设为 1692px 后内容宽度正好是卡片宽度，原生渲染按 `Native.cardViewport` 报告的可见卡片宽度只绘制左侧 960 宽，不再纵向拉伸，也不会露出内容容器外的空白。导航活动出画后由 `CardSplitSetting` 写入 `Settings.Global.key_launcher_split_screen=1`（普通安装经 `LocalAdb.runShell`，平台签名且授予 `WRITE_SECURE_SETTINGS` 时直接写 Settings），使其进入原厂左侧地图分屏界面；宽卡、全屏和关闭卡片时恢复为 0。写入保证值从 0 变为 1，避免导航的 `ContentObserver` 错过初始状态。双屏大窗与全屏保持原尺寸和原界面，不改系统分屏设置。

触摸仍按卡片可见宽高归一化，Android 还原后落在虚拟屏左侧对应区域；原生触摸热区和输入开关在布局稳定后启用。

驻车时用 ADB 依次切换全屏、三屏、全屏、三屏、右侧大窗、三屏、全屏。这组切换中导航副屏 86 和任务 1705 保持不变，三屏地图和原厂车辆视图均出画，底部无黑边，切回全屏可见车标。后续另一次副屏重建中，桌面进程未重启，系统记录任务 1705 移除后在副屏 87 创建任务 1706，三屏地图恢复显示。未捕获该次重建的具体触发原因。独立 JVM 测试 `android/test/CardRecoveryTest.kt` 覆盖窄卡尺寸、黑帧计数、重试上限、切回恢复和独立打开。未在行驶引导期间验证。

## 所需权限与 queries

| 项 | 普通安装 | 平台签名构建 |
| --- | --- | --- |
| `<queries>` 三个导航包 | 必须，否则 `getLaunchIntentForPackage` 返回空 | 必须 |
| `android.permission.INTERNET` | 必须，应用内 adb server 与 `ShellTouch` 都使用回环 socket | 不需要本机 ADB 时也保留 |
| `android.permission.INJECT_EVENTS` | 清单里已声明，但不会被授予，没有作用 | 必须，触摸转发的前提 |
| `android.permission.INTERNAL_SYSTEM_WINDOW` | 清单里已声明，但不会被授予 | 必须，否则只能嵌入声明了 `allowEmbedded` 的界面 |
| `android.permission.ADD_TRUSTED_DISPLAY` | 清单里已声明，但不会被授予，没有作用 | 直接路径必须，允许应用在受信副屏继续启动二级页面 |
| `android.permission.WRITE_SECURE_SETTINGS` | 清单里已声明，但不会被授予，写导航分屏状态走本机 ADB shell | 直接写 `key_launcher_split_screen` 需要 |

普通安装使用本机 ADB 无需额外申请 Android 运行时权限。其他设备按系统提示允许调试或完成无线配对。

## 2026-12-19 平板验收

在 nabu（MIUI，API 33，2560 × 1600，Adreno 640）上通过本机 ADB 5555 打开系统计算器。首次非黑帧为 1648 × 1212，窗口列表没有应用卡片附属窗口。

- 在卡片内输入 `+8` 后计算器显示 `77+8 = 85`。打开分屏菜单后点遮罩关闭，底下的按键未收到点击。
- 拖动分隔条时画面连续可见。松手后虚拟屏从 1648 × 1212 缩为 824 × 1212，退格两次恢复 `77`。拖回宽布局后显示器编号仍为 31。
- 右上角关闭和底栏主页分别验证，副屏均被移除，焦点留在桌面。再次选择计算器可重新出画。
- `android/test/CardTouchTest.kt` 验证宽窄布局坐标、多指抬起和重排、取消、序列化及主屏和跨屏拒绝。可用 Kotlin 编译器将测试、`android/kotlin/shell/ShellTouchClient.kt`（含 `android/kotlin/ShellTouch.kt` 的 `app_process` 入口）一同编译，编译和运行的类路径包含 SDK 34 的 `android.jar` 与 Kotlin 标准库，入口为 `dev.deepal.desktop.CardTouchTestKt`（包 `dev.deepal.desktop.shell`）。这项测试不涉及真机注入。

### 二级页面回归

旧版虚拟屏 38 由桌面创建。计算器打开设置时系统记录 `Not allow to launch ... CalSettingsActivity ... on display 38`，任务 80 被移到主屏。改由 Shell 创建受信屏后，`dumpsys activity activities` 显示计算器首页、设置、隐私设置三个 Activity 都在显示器 39 的同一任务 80 中。主屏 0 仍显示桌面。在三级页将宽度由 1648 缩到 824 后，点击应用内返回箭头两次回到计算器首页，关闭卡片后副屏释放。显示器和任务编号每次启动可能不同。

### 触摸与焦点回归

在 nabu 上用 ADB 在主屏模拟点击计算器右上角菜单。每次先确认菜单已关闭，点击后用 `dumpsys window windows` 检查是否出现 `PopupWindow`。宽卡片点击主屏坐标 (1610, 245)，窄卡片点击 (786, 245)。95 毫秒的点击用起止位置相同的 `input swipe` 模拟。

| 布局与路径 | 快速点按 | 按住 95 毫秒再松开 |
| --- | --- | --- |
| 修复前，宽卡片转发 | 3/6 | 2/6 |
| 修复前，直接点虚拟屏 (1578, 55) | 未测 | 6/6 |
| 修复后，宽卡片转发 | 6/6 | 6/6 |
| 修复后，窄卡片转发 | 6/6 | 6/6 |

分屏菜单展开后按系统返回键，计算器保留在设置页。关闭钮、轻点遮罩和按住遮罩再松开均可收起菜单，底层计算器未收到遮罩点击。关闭卡片、点击底栏主页后均确认副屏释放且焦点回到桌面。重新打开计算器，第一次点击即可打开菜单。以上测试使用系统模拟触摸，未覆盖手指实测或实车环境。

## 限制与待验证项

- 无线调试配对、真机双指缩放、两个槽位同时出画和 EGL 上下文丢失恢复尚未验证。
- 直接路径每次进程启动都会短暂创建一个虚拟显示器再请系统裁决；本机 ADB 路径创建后直接使用。原厂导航、桌面等组件若监听显示器变化可能被触发，未实测；需要时可记住被拒绝的结果。
- 隐藏接口是否对平台签名应用放行取决于系统的隐藏 API 策略，未验证。
- 输入法位置由系统策略决定。明确指定主屏或触发厂商窗口仲裁的应用仍可能跳到主屏。
- 原厂桌面与导航都集成了 `com.tinnove.windowarbitration.sdk`，厂商窗口仲裁是否会把导航拉回主屏未知。
- 原厂导航窄卡改为左侧分屏裁剪绘制后，尚未在 C518 实车验证；`key_launcher_split_screen` 写入及导航进入 `APP_OUT_LEFT_MAP_SPLIT` 后的实际画面、触摸命中需按上节步骤复测。
- 黑帧采样是启发式的：应用自身持续显示纯黑画面会被误判为离开。

## 未采用的路径

- **Shizuku**：尚未接入；本机 ADB 已实现，Shizuku 可作为后续可选通道。
- **MediaProjection**：不提供向副屏启动应用或跨应用注入触摸的权限。
- **`ActivityOptions.setLaunchBounds` 自由窗口**：公开接口，但依赖车机启用 freeform，窗口永远盖在桌面上、无法随拖动隐藏，未验证，未启用。
- **导航应用自带的 `PresentationService`**：清单中存在，是否会把地图投到副屏未知。

## 实车验收步骤

检查导航和应用卡片时，分别切换三屏、宽卡和全屏。原厂导航窄卡检查左侧界面无拉伸、触摸命中且切回全屏或宽卡后恢复正常界面，其余卡片核对虚拟屏高度与卡片高度一致，顶部没有独立的空白行。三点和应用卡片右上角的 × 默认只显示图标，按下时显示反馈，松开后恢复透明。点击三点两侧的应用工具栏应命中对应位置，轻点三点打开分屏菜单，拖动三点可换位，右上角关闭钮仅关闭应用卡片。系统导航栏改变窗口高度后重复检查。

只读命令，车辆静止并挂 P 挡时执行；车机 ADB Shell 可能要求厂商调试口令。

```sh
adb shell pm list packages | grep -E 'wecarnavi|autonavi'
adb shell pm list features | grep -iE 'freeform|secondary_displays'
adb shell dumpsys activity activities | grep -E '^Display #|ResumedActivity|topResumedActivity'
adb logcat -s LocalAdb ActivityViews ShellTouch YuriGLES
```

普通安装且尚未授权时，按提示完成本机 ADB 授权。检查日志中的“本机 ADB 已连接”“受信显示器 #N”“已请求在显示器 #N 启动”和“GL 已收到非黑画面”。中屏应显示导航并可点击。切换 2:1、1:2、换位及回三分屏都不应重复拉起应用。若本机 ADB 不可用，应回退到独立打开入口。
