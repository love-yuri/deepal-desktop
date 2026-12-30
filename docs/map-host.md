# 导航和应用窗口（MapHost / AppHost）

## 合并包：高德同进程托管

导航卡片默认显示高德 17.06。做法不是虚拟屏，而是把桌面与高德合并成一个 APK（包名是桌面的 `yuri.deepal.desktop`，高德按自己的逻辑照常运行，CarUI 同样改了包名），高德的 `NewMapActivity` 在桌面的进程里按正常生命周期运行，它的界面窗口由 `HostedCard` 接管成桌面主窗口之下的子窗口，SurfaceFlinger 直接合成；桌面 GL 把卡片矩形擦成透明（`Canvas2D::erase_round_rect`，`BatchKind::Erase`）露出下层画面，触摸在同进程直接 `dispatchTouchEvent`。

构建：先 `build-android.bat` 产出桌面原生库，再 `python -I deepal-amap/merge.py --install`。合并脚本不改动高德的任何 dex 与 so，只追加 `classes9.dex`（桌面 Kotlin + 被 R8 收缩并改名的标准库）、桌面的三个 so、`assets/resources`、原版 APK（`assets/origin/base.apk`）和新清单，然后 zipalign、用桌面的调试密钥签名，`adb install -r` 后核对 SHA-256。独立桌面包（同样是 `yuri.deepal.desktop`）不含高德，导航卡片回退到原有的虚拟屏路径。

改包名有几处连带处理：清单只能按高德的包名链接（它的资源都是本包私有资源，换包名后 aapt2 拒绝引用），所以链接后用 `manifest_tool.py repackage` 直接改写二进制清单里 `<manifest package>` 这一个属性；显式写死为高德包名的 `taskAffinity` 改成新包名（否则这些 Activity 会落到另一个任务栈），`authority` 和权限名里以高德包名开头的部分也改成新包名（高德部分代码用 `getPackageName()` 拼 `adiuprovider` 等名字），深链 host 保持不变。两个多进程 SharedPreferences 的 provider（`MPSharedPreferences`、`DwMultiProcessSp`）代码里写死了原包名 authority，所以它们同时挂新旧两个 authority（FileProvider 子类会拿整串 authority 查 meta-data，不能挂多个，保持单 authority）。签名改写按新包名匹配本包的 `PackageInfo`。默认还会从 `--carui` 指向的 CarUI 魔改包（`高德地图/Amap高德地图17.07 CarUI高阶优化版V1.3_com.amap.carui.apk`）带入手机推送路线所需的 GBL 引擎层，合并包因此增大约 60 MB；加 `--no-carlink` 可省略。

进程名：高德代码把原包名硬编码成进程名（`com.autonavi.minimap.app.init.Process` 枚举的 `MAIN.name` 是 `com.autonavi.minimap`，子进程是 `com.autonavi.minimap:locationservice` 等）。改包名后主进程被识别成 `OTHER`，`DumpCrash` 不初始化 `dumpCrash` 句柄，`NewMapApplication.startLaunch` 调 `ModuleService.init` 时 native 侧解引用空指针崩溃（车机上表现为打开即闪退、tombstone 在 `libamapmain.so` 的 `ModuleService::init`）。清单里不能用 `com.autonavi.minimap:locationservice` 这种非冒号开头的全局进程名（AOSP 14 解析器 `buildCompoundName` 会触发 `ParsedActivityImpl cannot be cast to String`），所以 `HostFactory` 在 Application 创建前把高德进程枚举（`com.autonavi.minimap.app.init.Process`、`com.amap.bundle.perfopt.enhanced.process.Process`）的 `name` 字段改写成当前包名下的真实进程名（`yuri.deepal.desktop` 和 `yuri.deepal.desktop:locationservice` 等）。`ProcessUtil`（计步器）与 `SplashChildProcessVApp`（子进程预加载）里还留着硬编码原包名的判断，功能不受影响，未处理。

窗口与焦点：

- `HostedCard` 在 `NewMapActivity` 创建后、系统 resume 之前，用桌面的 `WindowManager` 把 `DecorView` 以 `TYPE_APPLICATION_MEDIA` 子窗口加到桌面之下，并把 Activity 标记为“窗口已添加”，系统不再添加自己的全屏主窗口。Activity 自己 `updateViewLayout` 时参数保持子窗口类型。
- 内容子窗口不可聚焦。另有一个全透明、不可触摸的 `TYPE_APPLICATION` 主窗口（令牌是 Activity 的 `mToken`）承接焦点：返回键先交给桌面关弹层，否则转给高德；`ImeAnchor` 把输入法连接转给高德当前聚焦的编辑框，硬件按键也转过去。高德的弹层和搜索面板是独立的窗口树，`HostedCard` 枚举 `WindowManagerGlobal.mViews` 给它们挂焦点监听，每次触摸分发后按当前焦点同步锚点（高德的搜索框在聚焦之后才设置输入类型，不能用 `onCheckIsTextEditor` 判断）。
- 弹层的窗口令牌换成桌面主窗口的，否则系统拒绝以子窗口为父添加 `PopupWindow`。Activity 销毁时界面窗口由系统移除（`mWindowAdded` 为真），`HostedCard` 不重复移除。
- 搜索结果和地点详情可能收到高德要求登录的响应。高德为此启动独立的 `com.autonavi.bundle.account.AccountActivity`，并可能要求用户在验证窗口内完成操作。`HostedCard` 让这些窗口按正常 Activity 生命周期显示，输入法和回调均归高德处理。原先在 `onActivityPostCreated` 一律执行 `finish()` 会使登录页在显示前就被取消，地点详情只能提示网络错误。其余独立页面沿用原有规则。
- 拖动分隔条和顶部换位共用 `CardCover`。达到拖动阈值后，图标和不透明底盖住应用及其浮动按钮。卡片随手指移动，底下的托管窗口或虚拟屏保持原位和尺寸。吸附完成后才提交最终布局。托管地图首页等宽换位时直接定位并请求新帧，短拖复位时复用原画面。遮罩消失前不向应用转发触摸。
- 托管窗口通过 `hostedPlace` 接收目标矩形和布局编号。`Native.hostedBounds` 回报对应布局的实际矩形和出画状态。即使换位前后卡片等宽，也要等待新布局的回报。窗口提交后检查高德独立的 SurfaceView 尺寸与渲染帧计数。首页等底图推进两帧再核对车标，校正定位后从新视角重新计帧。若 1.8 秒内仍未确认底图帧，仅在窗口已到位且提交过画面时回退到窗口帧，否则恢复导航入口。虚拟屏在尺寸变化后等新纹理到达且 GL 非黑采样通过，再回报可见尺寸。
- 全屏时地图与外部应用的窗口原点为 (0, 0)，宽高覆盖整个桌面。桌面在应用上方绘制两栏，顶栏 94 px、底栏 162 px 范围内的按下事件由桌面处理。高德仅为搜索、定位等控件和二级页面内容预留栏位，底图覆盖整个窗口。
- 高德主界面清单声明了竖屏；合并脚本把托管 Activity 的方向改成与桌面一致的 `sensorLandscape`，否则每次托管界面启动或重建都会把整屏短暂旋转到竖屏再转回横屏（表现为启动时先竖屏再横屏）。
- 托管窗口要挂到桌面主窗口下（`LayoutParams.token` 为桌面窗口令牌），同时把它 `AttachInfo.mWindowToken` 换成桌面主窗口令牌，高德自己的 `PopupWindow` 才能挂到主窗口（窗口管理器不允许把弹出窗口挂在类型 1001 的子窗口下）。但 `ActivityThread.handleResumeActivity` 在恢复时可能用 Activity 的主窗口参数再调一次 `updateViewLayout`，把 `WindowManagerGlobal.mParams` 里的参数换回带桌面主窗口令牌的 PhoneWindow 参数；`WindowManagerGlobal.setStoppedState` 递归到子窗口时就会反复命中托管窗口自身，抛 `StackOverflowError`。`HostedCard` 在挂窗、每次绘制、恢复后的 `post` 和暂停前把 `mParams` 里对应托管窗口的参数换成令牌为桌面 Activity 令牌的副本（不改 ViewRootImpl 的 `mWindowAttributes`），桌面停止时仍会连带停止托管窗口，递归不再自环。
- 生命周期恢复：桌面 `onStart/onStop` 通知 `HostedCard` 前后台，销毁时先撤下原生擦除和触摸状态（`Native.cardHosted(0)`/`MAP_EMBEDDED=0`）再等旧 Activity 彻底结束 500ms 后重新拉起；启动失败、超时或界面存在但不出画时按退避重试，回到前台或卡片布局变化（例如切全屏）也会立即补拉。`launchIntent` 带 `HOSTED_OWNER` 额外字段，生命周期回调只认自己拉起的托管 Activity，避免同进程出现重复桌面实例时互相抢窗口。
- 重复入口：本应用作为默认桌面时必须用 `HOME` 意图拉起（开机自启的 `am start` 和 `startActivity` 都按当前默认桌面判断），否则 `am start -n` 会创建标准任务，按 `HOME` 时系统再建一个 home 任务，同一进程出现两套桌面实例。若仍出现重复实例，新实例只作为占位服务胶水生命周期（原生 `android_main` 检测 `isShellOnly` 不创建窗口），随后把已有的桌面任务带回前台并退出占位入口。
- 拖动回弹放大到 1.017 倍时，GL 只绘制遮罩和拖柄，不擦出透明洞。恢复显示后，`DisplayCard` 仍先铺底，再把擦除范围限制在实际窗口和圆角卡片的交集内，避免窗口管理器异步更新时边缘露出桌面。
- `HostedAmapChrome` 将首页服务面板 `NewQuickServiceView` 切到 `COLLAPSED` 并隐藏，同时隐藏底部导航栏 `LiteTabBar` 和活动浮窗容器 `MapWidgetContainer`。地图左上角的搜索按钮打开高德搜索主页，右下角的定位按钮将车标锚点移到卡片水平居中、纵向 2/3 处并继续跟随。右上角的齿轮由桌面绘制，三个按钮均留出 88 × 88 的热区和 16 的边距。高德页面标识为 `MapHomePage` 且没有车机登录面板时显示这些按钮，进入二级页或图层面板后隐藏，返回首页时恢复。
- 点齿轮打开“高德地图设置”（`src/views/map_settings.cppm`）。手机高德地图登录通过高德账号服务的 `openLoginHomePageInAccountActivity` 打开应用内弹窗，已登录时在卡片里查看用户信息。车机高德登录沿用 `CarLink`。车牌设置进入车辆选择页，无车辆时由高德引导添加。皮肤、语音分别进入主题广场的皮肤和语音包标签。地图设置进入图层页，可选择地图模式和路况等显示项，更多选项从“地图、字号设置”进入。桌面通过 `openMapSetting` 向当前托管会话传递固定编号，数据与偏好均由对应服务维护。页面无法打开时提示该项暂不可用。
- 高德 17.06 的 `isLogin` 只需要账号核心。实测登录页打开后，负责验证码等操作的业务服务仍可能未初始化。`HostedCard.onActivityPreCreated` 在高德创建 `AccountActivity` 前调用 `AccountServiceAdapter$AccountServiceAdapterHolder.a.d()`，由 SDK 按需初始化并返回 `BizService`。设置和地点请求共用此入口。升级高德时需复核这两个混淆名称。初始化失败时保留原生登录页，仅记录异常类型。
- 设置入口和地点详情共用高德的 `AccountActivity`。合包时 `deepal-amap/manifest_tool.py` 为该页指定半透明主题，系统在创建窗口时就会保留下层桌面和地图。`HostedAccountDialog.kt` 将窗口居中，最大 960 × 1040 px，圆角 42 px，桌面背景调暗 26%。在系统键盘上方的可用区域内四周至少留 48 px。高德会把内容的左右内边距再扣作安全区，因此直接调整窗口尺寸。地图卡片的拖柄留白只作用于卡片自己的视图。
- 账号页仍使用高德的焦点、输入控件和验证回调，保留独立验证页的原有主题。轻点遮罩关闭弹窗，不向桌面透传触摸。软键盘展开时先按系统返回收起键盘，再按返回可退出登录页。
- 手机高德登录后，地图设置首行左侧仍可查看资料，右侧“退出登录”经二次确认才发起请求。车机高德沿用互联账号面板里的退出按钮。两者独立，桌面不读取账号资料，也不清除应用数据。
- `HostedPhoneAccount` 在地图首页显示、登录窗口返回和高德通知状态变化时调用 `isLogin`，通过 `CardKey.MAP_PHONE_LOGGED_IN` 仅上报布尔值。高德 17.06 的 `IAccountService.logout` 为空实现。确认退出后沿用高德 `LogoutAction` 的 `BizService.b.logout` 和两层回调（`com.autonavi.minimap.account.sdk.c`、`o9`），让 SDK 完成退出后的同步。更换高德版本时需核对这些类型与签名。重复请求会被合并，回调或 12 秒超时后再次查询登录状态，只有确认已退出才显示成功。
- 手机登录和地点详情回归检查（2026-12-31，nabu 平板已通过）
  1. 在未登录的设备上打开齿轮中的“手机高德地图登录”。检查“高德账号业务服务已就绪”先于“高德账号验证窗口已创建”。系统返回应恢复地图与工具按钮。
  2. 未登录时从搜索结果打开地点。若高德要求验证，账号窗口应正常显示，取消会回到原列表或详情。需要验证的内容可能仍无法加载。车机扫码和手机账号是两个独立入口。
  3. 由用户在高德原生页获取并输入验证码，确认回到地图后地点详情可加载。进入 `VerificationCode.page.js` 只说明到达验证码页，登录和详情显示以设备上的实际结果为准。仅检查页面事件和服务状态，勿记录表单内容、验证码或凭证。
- 首页定位跟随由 `HostedAmapChrome` 控制。高德 17.06 的原生跟随会按已隐藏的底部面板预留空间，定位更新时会把车标拉回偏上的位置。首页用 `IGpsLayer` 的自由浏览模式（`normal`，值 2）显示实时车标，由桌面每 250 ms 核对最新定位的屏幕投影。`getP20ToScreenPoint` 已计入地图锚点，直接与卡片内目标比较。任一方向偏离超过 4 px 时，用 `setMapCenterScreen` 按当前缩放和角度回正。地图动画中暂停自动回正，触摸地图期间和松手后 10 秒内保留用户视野。从搜索或路线页回到首页恢复卡片居中。进入导航后由高德导航页自行跟随。
  - 点击右下角定位按钮时，桌面用高德的 `addMapAnimation` 在 650 ms 内平滑移回当前位置，同时恢复首页首次定位的 15 级缩放、正北朝上和垂直俯视。即使车标已对齐也能恢复视角。桌面先在独立的 `getNewMapState` 中按最终视角反算地图中心，使车标直接落在水平居中、纵向 2/3 处。系统关闭动画或动画接口不可用时，沿用 `setMapStatus` 和 `setMapCenterScreen` 直接回位。松手 10 秒后自动跟随只校正位置，保留手动调整的视角。
  - 换位或切换全屏、双屏、三屏时，高德首页在遮罩下直接恢复定位按钮的目标视角，结束本次自由浏览。全屏时按两栏之间的可用高度计算车标位置。短拖复位、取消、重复选择当前布局、开关弹层不触发回定位。搜索、路线规划和正在进行的驾车导航保留各自的视角。
  - 2026-12-31 在 nabu 平板三分屏录屏复测。单独平移和放大、倾斜后再平移两种情况下，点定位后画面连续变化约 0.62 秒，落点与拖图前一致，未见结束时二次跳动。动画中重新拖动可接管地图，再点定位可正常回位。
  - 2026-12-31 在 nabu 平板三分屏复测。放大或倾斜地图后点定位，底图均恢复默认视角。缩小并拖动地图，等待 10 秒后车标回到锚点且保留缩放，此时再点定位仍能恢复默认比例，连续点击保持稳定。平板未触发地图旋转，非零朝向归零仅通过 JVM 测试验证。
  - 2026-12-30 在 nabu 平板三分屏（地图卡片 960×1344）复测。固定设备并等首页定位完成，录屏逐帧比对地图道路。旧逻辑 15 秒内出现 8 次约 253 px 的纵向跳变，车标在卡片内纵坐标 415 和 668 附近来回切换。修复后 60 秒共 6,865 帧，未见同类跳变，期间有一次约 5 px 的定位修正。拖动后第 1 秒和第 7 秒仍保留拖动位置，第 11 秒回到中心。点定位后车标在 (481, 895) 附近，从搜索页返回后恢复到 (481, 672) 附近。实车行驶中的连续跟随仍需验证。
- 选点、搜索输入、搜索结果、地点详情和路线规划的顶栏避开三点拖柄。为保留完整底图，`HostedAmapChrome` 只给对应页面的 `RootLayout` 留出 88 px，搜索输入页扣除滑动面板已有的透明高度。高德 17.06 的 AJX 仍按整窗计算正文高度，`constrainPageHeight` 沿用页面提供的分栏布局，将 `DisplayInfo.g`（正文高度）限制在 `b`（视图高度）以内。更新高德版本时复核页面标识和这两个字段。
  - nabu 平板 2560 × 1600 实测，三屏和全屏的顶栏都从卡片内 y = 88 开始，正文高 1256 px。全屏左栏宽 701 px，切回三屏为 960 px。检查了键盘输入、联想、结果、地图选点、路线规划和逐级返回，底部“开始导航”完整显示。
- `HostedDensity` 在创建托管窗口前把高德页面密度固定为 1.67，并同步 AJX 的尺寸换算。切换宽度时只更新窗口几何。高德会缓存转向箭头和距离的像素尺寸，导航中途改密度会导致窄卡上路名与距离重叠。托管结束时恢复 Activity 和应用各自的原始密度与字号缩放。
- 应用身份与启动入口：合并清单以桌面清单为准覆盖 `versionName`/`versionCode`（1.0/1）与 `application` 的 `android:label`（`deepal-desktop`），并把高德 `v3_icon` 各密度图标换成桌面图标（`merge.py` 的 `make_icons`）；同时删除高德自带的启动别名 `com.autonavi.map.activity.SplashActivity`（指向 `NewMapActivity`，`MAIN/LAUNCHER`）。否则启动器里会出现两个图标（一个指向桌面的 `DesktopActivity`，一个指向高德 `NewMapActivity`），点后一个会直接以普通全屏 Activity 启动高德，绕过 `HostedCard`，表现为“打开不是三分屏而是授权定位/全屏高德”。`DesktopActivity` 加 `android:clearTaskOnLaunch="true"`：进程被系统回收后从启动器重进会先清掉任务栈里的托管 `NewMapActivity`，只恢复桌面，再由 `HostedCard` 重新拉起并托管。合并包 `versionCode` 从高德的 170600 降到 1 后，覆盖安装旧包需要 `adb install -r -d`（`merge.py --install` 已带 `-d`）。
- 高德安全模式：应用启动后 15 秒内发生异常退出会把 `files/boot/<version>/crashCounter` 加一，累计到 2 次就置 `SafeModeHelper.f=true`，`NewMapActivity.onActivityCreate` 随即启动全屏 `SafeModeActivity` 并结束自己；托管模式下会形成“销毁 → HostedCard 重启 → 再进安全模式”的死循环。`HostedCard.onActivityPreCreated` 在 `NewMapActivity` 创建前清掉 `SafeModeHelper.f/g` 并删除 `crashCounter`/`crash.tag`，`onActivityPostCreated` 结束任何漏出的 `SafeModeActivity`。
- 托管高德和桌面共用 `Appearance.isDark`。托管界面创建、恢复和桌面配置变化时，`HostedCard` 同步高德页面主题和驾车日夜设置。高德 17.06 的 `NaviModeSet` 取 17（日间）或 18（夜间），不用 16（日出日落自动切换）。导航页挂载及收到 `deepal.desktop.appearance` 时调用高德自己的 `doUpdateNaviMapMode`，同时刷新底图、转向提示和行程栏。首页底图会在冷启动或从其他页面返回后异步恢复，`HostedAmapChrome` 在已有的首页跟随检查中核对 `getMapTime`，只在不一致时更改昼夜，保留地图类型和图层状态。
- 高德顶部道路指引的原配色 `@Color_Travel_BG_TBT` 在日间仍为深蓝。`deepal-amap/oajx_patch.py` 将 `GuideHeader` 的底色改为 `@Color_BG_CarNavi_L2`，距离和路名使用主题文字色。普通指引和路口指引沿用高德实时转向图，日间用 `filter.brightness` 将白色箭头调成与距离同色的深灰，夜间和绿色出口提示亮起时保留白色。验证时在同一次导航中从浅色切到深色再切回，分别检查顶部指引、底图和底部行程栏。
- 驾车时由高德 `CarNaviPage` 渲染地图、转向和引导。托管卡片采用上下布局，普通和车道级跟随视野的左右边距对称，车标落在卡片中线，前方道路保留较多空间。顶部避开 88 px 拖柄，底部集中显示剩余距离、时长、到达时间与目的地，行程数据缺失时提示不可用。仅在有有效总里程时绘制进度。全览时允许地图缩放至整条路线。拖图后可点“继续导航”，`HostedNavi` 保留空闲自动恢复跟随的逻辑。
- 驾车跟随使用高德的 3D 车头朝上模式。车道级还会按前方弯道预转镜头，`HostedLaneCamera` 将高德下载的 `LaneVisionConfig.data` 复制到应用私有缓存 `deepal-lane`，仅将驾车视角的 `maxCurveAngle` 和 `cameraMoveAngle` 置零。其余资源链接到原目录，地图朝向、缩放和俯仰仍由高德实时计算。副本不可用时沿用高德原配置。回归时选一条起点靠近连续转弯的路线，核对切入车道级、取消全览和拖图后恢复跟随时车头均向上。
- `deepal-amap/navigation_eta.js` 使用导航回报的 `routeTotalDist` 和 `routeRemainDist` 定位进度条中的小车。高德的 `NaviEventTypeLightBarInfo` 事件独立更新前方路况，按快照的 `remainLength` 定位首段起点，再按每段 `length` 累加。定位更新时只裁掉车后的部分，将已驶里程置灰。未知路况用蓝灰色，缺失总里程时隐藏行程条。剩余里程数字与当前路段同色。修改后运行 `node --test deepal-amap/navigation_eta.test.cjs` 检查路况滞后、重算、窄卡和到达边界，再重新生成导航资源。
- 程序化起导航：`DesktopActivity.startNavigation(lon, lat, name)`（C++ 经 `invoke_host` 调）→ `HostedCard` → `HostedAmapChrome` → `HostedNavi.start`。走原版 `DriveManager.a/d`（反射）：`d(activity, bundle, null, end, isSimulate=false, false, null, 0)`，PageBundle 的键与原版 `startNavi` 一致（IsSimNavi/NaviFlags/NaviMethod/StartPOI/GPSPosition/ThrouthPOI/EndPOI），**起点传空**让高德用它自己定位服务里的最新位置（用宿主定位当起点会差几百米，页面提示"请回到规划路线上"，偏离路线时车道级也不会进）。原版 `startNavi` 还会先 `checkHasGps`，直接调 `d` 绕过。首页要几秒才建好，太早调会被丢掉，所以每 1.5 s 重试直到栈顶出现 `AjxRouteCarNaviPage`（最多 8 次）。
- 起导航前要关的弹窗：未登录时首页弹"快速登录"（`Ajx3DialogPage`，按 `getAjx3Url` 只认 `QuickLoginDialogPage`，调页面上下文 `finish()`）；首次进导航弹"驾车导航使用提示"（AJX 自绘，窗口里没有 TextView）：原生弹窗能找到文案为"同意"的 TextView 就点，栈顶是权限提示页时再按弹窗右下角固定位置注入一次 DOWN/UP。
- 托管 Activity 是高德主界面的子类 `dev.deepal.desktop.shell.HostedNaviActivity`（`android/amap/smali/.../HostedNaviActivity.smali`，d2j-smali 汇编后由 `merge.py` 的 `merge_host_dex` 用 d8 并进桌面的 `classes9.dex`——单独放 `classes12.dex` 运行时找不到类：高德组件工厂换过的 ClassLoader 不认多出来的 dex，模拟器实测 `ClassNotFoundException`；清单条目由 `manifest_tool.py merge --hosted-subclass` 从 `NewMapActivity` 克隆，主题/方向跟 `--hosted` 一致、不带 intent-filter）。子类只覆写 `setRequestedOrientation`：高德手机版会把自己锁成竖屏并连带把整块屏幕转成竖屏，子类一律按回横屏。高德自己的 `NewMapActivity` 被深链、推送等入口拉起时，`HostedCard.onActivityPostCreated` 把它的 Intent 转交给托管实例（从应用上下文发 `NEW_TASK`，singleTask 走 onNewIntent；不能从 Activity 调 `startActivity`，高德重写了它）并结束它。手机推送路线的 `kHostedActivity` 同样指向子类。
- 启动托管界面前 `HostedNavi.prepare` 补两条原版启动流程里默认有的记录：隐私门 `PermissionManager.b()` 读 SharedPreferences `versionName`（要求 ≥ 10.73.0，合并包版本号已改成高德的 170600/17.06.0.2020，见 `android/AndroidManifest.xml`）；`StorageUtil.f()==-1` 时先 `StorageUtil.g(true)` 登记，否则权限通过后会去申请存储权限并弹引导页。
- 导航布局由 `deepal-amap/oajx_patch.py` 中的 `PATCHES` 维护。跟随时收起普通 GPS 车速、浮动助手、竖向路况条、车周指南针和终点直线，保留转向、车道、区间测速、全览和退出确认。更新后先运行 `python -I deepal-amap/oajx_patch.py build` 生成并校验 `android/amap/assets/ajx.bundle/bundles.oajx`，再运行合并脚本。Android 只使用高德回传的数据，合并包和独立包都排除 Windows 预览底图与路线。
- `merge.py --install` 没给 `--serial` 时只装到唯一连接的设备，且拒绝手机（`M261DB`/`venice`）：2026-12-30 平板离线时它把唯一在线的设备（用户手机）当成了目标，安装失败才没装上；现在直接拒绝。
- 2026-12-30 模拟器（AVD `deepal`，Android 14 x86_64 + ARM 转译）静态启动验证：`adb install -r -d` 覆盖旧的 1.0 包后，桌面起来、`HostedCard` 拉起子类并把它的窗口接到桌面之下（960x1184）、`HostedNavi.prepare` 补上隐私版本记录、高德 Welcome 页在导航卡里出图；点同意后 `MapHomePage#Create` 开始，随即高德安全 SDK 按模拟器检测自杀（已知限制，与本改动无关，见下文“模拟器只用于验证这条链路的逻辑”）。`--no-carlink` 构建首次启动会自动弹车机端登录面板并报 `dlopen failed: library "libAutoDice.so" not found`，正式构建要带 CarUI。2026-12-30 手机（Xiaomi M261DB，Android 17/HyperOS，装着官方高德）验证：装包要先过 `INSTALL_FAILED_DUPLICATE_PERMISSION`（官方高德已占用 `com.amap.sdk.protected_provider.ACCESS_DATA`），`manifest_tool.merge` 从 deepal_amap 版移植了“声明的自定义权限一律改到新包名下 + `--unique-authorities`”（merge.py 固定传）；桌面首次以 HyperOS 小窗出现（点窗口右上 ⤢ 全屏后 2436x1120 横屏）；托管子类正常接管、隐私页出图、同意后首页加载；用户经高德自己的 UI 进入导航后，导航卡里显示的就是高德 CarNaviPage 直通画面（p3s：“请回到规划路线上”卡、车标、指北针、比例尺、高德自己的“继续导航”底栏，没有卫星角标）；`--es navi lon,lat,name` 程序化起导航一次成功（`起导航 -> true`，0.6 s 后 `CarNaviPage#Create`）。截图 `work/emu/p1s..p5s.png`。平板另见下条记录。实车动态引导仍需验证。
- 2026-12-30，2560 × 1600 静止平板，实际定位起导航。检查了 744 px 侧卡、960 px 三分屏、1728 px 右侧双屏和 2496 px 全屏。车标在跟随视角下分别对齐屏幕 x = 404、1280、1664、1280。窄卡和宽卡分别起导航，切回三屏后验证了全览、拖图后回正与确认退出。

签名与安全 SDK：合并包用桌面的密钥重签，高德自身与它带的安全 SDK（阿里 SecurityGuard 等）会从多个角度确认“自己是原版”，任何一个角度看到不一致就主动崩溃。`SignatureSpoof` 与 `libdeepal_host.so` 负责让所有读取路径看到原版：

- Java 侧读签名都经 `PackageManager`，而它返回的每个 `PackageInfo` 都由 `PackageInfo.CREATOR` 从 Parcel 还原，所以用 JNI 把这个 `CREATOR` 换成包装（`Field.set` 改不了 `static final`），本包的 `signatures` 与 `SigningInfo` 在创建时换成原版证书，并关闭框架的 `PackageInfo` 缓存。不替换 `IPackageManager`，进程里没有任何动态代理。
- 安全库还会直接读 APK 文件。重定向规则是“除 ART 与资源系统的调用链外，所有对真实 APK 的读取都改到随包携带的原版副本”，按两层返回地址排除，因为安全库读 APK 的方式包括：经自己的导入表、绕过导入表直接调 `fopen64`（libc 内部再经自己的 GOT 调 `open`）、经 Java 文件 API（真正打开发生在 libjavacore/libziparchive）。`readlink("/proc/self/fd/N")` 的结果改回真实路径，不暴露重定向。
- 安全库还用自带的 `svc` 指令发裸系统调用（代码段里有上千条）。seccomp 过滤器按指令地址只截获来自安全库代码段的 `openat/newfstatat/faccessat/readlinkat/statx`，内核向该线程发 `SIGSYS`，处理函数把路径换成原版副本后代为执行并写回返回值。不改安全库的代码与导入表，也不改 TracerPid；平板（内核 4.14）验证可用，车机待验证。
- 隐藏接口只放行 `Landroid/app/`、`Landroid/view/`、`Landroid/content/pm/`、`Landroid/os/` 四个前缀，不做全量放行。

以上由组件工厂 `HostFactory`（继承高德自己的 `AMapComponentFactory`）在 Application 创建之前完成，覆盖高德的全部进程；`appComponentFactory` 被替换本身不会触发崩溃（已对比验证）。

2026-12-28 在 nabu 平板验证：隐私同意后主进程、`:locationservice`、`:widgetProvider` 全部存活且无崩溃；地图瓦片、搜索联想、返回键、输入法键入（经锚点转发）正常；滑动地图触摸路由正常。同日复验首页精简：地图铺满卡片、底部导航与首页服务面板不显示，左上角搜索、右上角用户、右下角定位三个透明底白色图标按钮正常显示；拖动地图后点按定位按钮，当前位置回到卡片水平居中、纵向 2/3 处并保持稳定，点按搜索按钮进入高德搜索页（输入法弹出），返回后恢复纯地图界面；未登录时点用户按钮弹出“车机端登录”扫码面板，二维码按引擎下发的 PNG 图片直接显示。尚未验证：布局切换时子窗口跟随、长时间运行、车机内核的 seccomp 行为、车机上的系统栏与输入法。首次启动要从安装包解出 180 MB 的原版副本，各进程用临时文件加原子重命名避免竞争。改包名为 `yuri.deepal.desktop` 后，2026-12-28 在 Android 14 模拟器重新同意隐私验证：`installMainProcessModulesLiteEnd`、`NewMapActivity` 创建与地图加载都正常，`mpsharedpreferences` 等 provider 可解析；模拟器转译下后续后台线程仍会因 native 库/转译层 SIGSEGV，需真机（车机）确认。2026-12-28 在 nabu 平板（Android 13）用新包名复验：地图首页、卡片内触摸（切页）、多轮 HOME/设置往返（托管 Activity 每次重建后重新挂窗）、分屏布局切换（左侧大窗 → 三分屏，托管窗口位置尺寸跟随）均正常，无崩溃。2026-12-29 在 Android 14 模拟器复验应用身份与启动入口：启动器只显示一个 `deepal-desktop` 图标（label、版本 1.0、桌面图标），点图标进入三分屏桌面并由 `HostedCard` 托管高德；清数据后首次启动停在隐私同意页，杀进程后从启动器重进会先清掉任务栈里的 `NewMapActivity` 再重新托管，不会停在独立全屏高德。2026-12-29 在同一平板三分屏（960 px 导航卡）验证：首页首次进入与从路线页返回时定位点都在卡片正中；路线规划页与导航页底部信息在降低密度后排布正常，不再挤压；导航中车标水平居中、纵向 78%，拖动地图与全览都在 10 秒后回到跟随视角，退出按钮经确认条结束导航后页面恢复；顶卡转向箭头、底卡文字与路况条随导航数据变化。（以上为旧的重绘方案，2026-12-30 起改为直通，见下文。）

## 手机推送路线（CarLink）

参照 CarUI 的 `carsearch.patch.CarLink` 实现，让车机端接收手机高德"发送到汽车"的地点。CarUI 的做法是把高德**车机版**的 GBL 引擎层移植进手机版（手机版 17.06/17.07 自身没有这一层），再用反射驱动它的账号与消息推送服务；本仓库用同样的方式：

- **带入引擎层**：`merge.py --carui` 从 CarUI 包原样复制 `classes12/13.dex`（共 5729 个类，只有 `com.autonavi.gbl.**` 与车机版自带的 `com.autonavi.common.tool.*`，与手机版无重名，改名为 `classes10/11.dex`）、21 个 so（`libGbl.so` 的依赖链覆盖全部，约 160 MB）和 `assets/blRes`（引擎配置）。
- **引擎初始化**（`android/amap/kotlin/.../carlink/CarLink.kt`，参数与 CarUI 一致）：释放 `blRes` 到 `files/handcar-v1/cache` → `System.loadLibrary` `AutoDice`、`Gbl` → `ServiceMgr.initBaseLibs(BaseInitParam, IPlatformInterface)` → `initBL` → 授权模块 → 账号服务 `getBLService(1)` → 推送服务 `getBLService(2)`。`IPlatformInterface.getAosNetworkParam` 里补上 `diu`（本机持久化的随机 32 位十六进制安装标识）和 `adiu`（取高德宿主 `NetworkParam.getAdiu()`）。
- **账号**：`QRCodeLoginRequest` 下发的 `qrcode.data.buffer` 可能是 PNG 图片字节，也可能是文本；引擎把原始字节传给主进程，`QrCodec.resolve` 先按图片解码（与 CarUI 的 `qrBitmap` 一致，边长不超过 2048），否则把不超过 4096 字节的 UTF-8 文本用高德自带的 zxing 画成位图（内容含替换字符时判为无效）。手机扫码确认后 `QRCodeLoginConfirmRequest` 得到 uid（GBL 账号接口的成功码是 20007 而不是 0，以 uid 非空为准），并从 `getUserData()` 读取昵称、用户名、手机号随状态一起上报；之后 `MsgPushService.startListen(UserLoginInfo)`，每 15 秒巡检一次连接状态并按需重新监听。账号由引擎持久化，重启后从 `getUserData().uid` 恢复。
- **接收与导航**：`notifyMessage` 回调 `DestinationPushMsg`/`AimRoutePushMsg`/`AimPoiPushMsg` 解析出终点（GCJ-02），`userId` 与当前登录账号不同的消息丢弃；`id` 为空且 `messageId` 不大于 0 时不再生成默认编号，发送时间从 `createTime`/`sendTime` 解析（与 CarUI 一致，兼容数字秒/毫秒和常见日期格式）。去重键按 CarUI 规则：有消息编号时用 `id + 发送时间`，只有发送时间时用 `发送时间 + 坐标`，两者都没有时不拦截，避免多条消息共用默认编号导致后续发送被误判为重复而不再提示或导航。解析后从应用上下文给托管的 `NewMapActivity` 发 `amapuri://route/plan/?dlat=&dlon=&dname=&dev=1` 的 `NEW_TASK` intent：目标是 singleTask 且已在栈顶，系统直接走 `onActivityNewIntent` 解析 scheme（不能调 `Activity.startActivity`，高德重写了它并转给自己的 presenter，未初始化时会空指针）。
- **入口与界面**　地图右上角的齿轮 → 车机高德登录。面板（`CarLinkUi`）叠在托管的高德界面上。首次启动没有账号时自动弹一次扫码面板。未登录时显示“车机端登录”扫码页，已登录时显示“用户详情”（头像、昵称、手机号、UID、推送状态与退出登录）。面板打开时托管界面重建会恢复显示。关闭或按返回后，迟到的二维码回调不会再弹出面板。也可用 `adb shell am start -a dev.deepal.desktop.action.CAR_LINK -n yuri.deepal.desktop/dev.deepal.desktop.DesktopActivity` 打开。
- **进程与依赖**：引擎跑在独立进程 `yuri.deepal.desktop:carlink`（`CarLinkService`），主进程的 `CarLink` 负责面板、二维码绘制和发起导航，两边用 Messenger 通信（`CarLinkProtocol`）；引擎崩溃只结束它自己的进程，主进程会重新绑定让引擎重启。`HostedCard` 创建托管界面时绑定服务，托管界面销毁后引擎与监听继续。引擎进程里 `HostFactory.instantiateClassLoader` 把高德的 Application 换成普通的 `Application`，高德不在那里做任何初始化（高德自带的 androidx 把 `instantiateApplication` 标成了 final，只能这样替换）。独立桌面包不含这部分代码，`CarLinkHook` 按名字反射调用。

2026-12-28 在 Android 14 x86_64 模拟器（AVD `deepal`，2560×1440 @160，ARM 转译）上验证通过（当时引擎还在主进程、包名仍是高德的）：引擎初始化（授权状态 0）、二维码获取与显示、手机高德扫码确认登录（uid 6478…）、重启后账号恢复、推送通道连接（状态 0）、手机"发送到汽车"的地点接收与解析、导航 intent 送达托管的 `NewMapActivity`。之后改为独立进程并改包名为 `yuri.deepal.desktop`，在模拟器上复验了桌面与托管高德启动、`:carlink` 进程里的引擎初始化与二维码获取；跨进程的登录确认与推送接收沿用同一协议，尚未再次用手机验证。未验证：高德收到 scheme 后在卡片内规划出路线（见下）。

模拟器只用于验证这条链路的逻辑，不能代替真机：转译下 `libdeepal_host` 的 seccomp 守卫不起作用（系统调用由 x86 侧发出，指令地址过滤不匹配），加上 SecurityGuard 的模拟器检测，高德一同意隐私就会自杀，所以模拟器上看不到路线规划画面；桌面 GL 文字在模拟器的 GLES 转译下也会渲染成乱码。为了在转译环境跑起来还改了两处：`DesktopActivity` 用 `HiddenApi.setenv` 让原生库自己写 `YURI_FILES_DIR`（转译层下 Kotlin 的 `Os.setenv` 与原生 `getenv` 环境互不相通），以及 `CarLinkHook` 反射桥接的正确参数类型。真机上这两处行为不变。

## 全部应用（虚拟屏路径）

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
| 拖动、换位、吸附、直接切换布局 | 保留会话并暂停应用输入。图标遮罩随卡片移动，布局稳定后只在尺寸变化时调用 `resize`，等新画面就绪再淡出 |
| 弹层 | 保留画面，暂停应用输入 |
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

## 2026-12-30 真机闪退与车机登录二维码修复

手机（M261DB，HyperOS / Android 17，内核 6.18）上合并包出现过三类闪退与二维码不加载，已修复：

- **安全库自杀（SIGSEGV in libsgmainso）**：Android 17 的 `/proc/self/maps` 会把长路径中间缩成 `...`（例如 `/data/app/~~Ai1DQXGR...sktop==/base.apk`），原生 `HiddenApi.mappedApk()` 拿到的缩写路径打不开，`SignatureSpoof.ensurePristine` 解压原版 APK 失败，随包原版副本没解出、APK 重定向没生效；SecurityGuard 读到调试签名的真实 APK 后在网络线程（`N-nest/updatable`、`N-faas/amap-nav`、`LotusPool Thread`）主动以 SIGSEGV 结束进程。修复：`SignatureSpoof.prepareApkRedirect` 优先反射 `ActivityThread.mBoundApplication.appInfo.sourceDir` 取完整 APK 路径，`mappedApk()` 只作兜底。三个进程都应在日志里看到“APK 重定向已生效”。
- **启动竞态空指针**：桌面在进程起来后 0.3～0.5 秒就拉起 `HostedNaviActivity`，高德 `NewMapApplication` 还没注册 `AppInterfaces.sAppMonitorService` 时，`SafeAreaManager.reportNavigationBarType` 会空指针。修复：`HostedCard.launchIfReady` 启动前检查 `com.amap.AppInterfaces.getAppMonitorService() != null`，未就绪每 150ms 重试（最多 12 秒）。
- **锁屏/解锁时 StackOverflowError**：`ActivityThread.handleResumeActivity` 在 `isForward=false` 的 resume 里会拿 `ViewRootImpl.mWindowAttributes` 调 `updateViewLayout`，把 `WindowManagerGlobal.mParams` 里托管窗口的令牌换回桌面主窗口令牌；该令牌又等于 `adoptMainWindowToken` 写入的 `AttachInfo.mWindowToken`，`WindowManagerGlobal.setStoppedState` 递归时命中托管窗口自身造成栈溢出（`WindowManagerGlobal.java:939/949`）。修复：`HostedCard.normalizeStoppedStateToken` 同时把 `ViewRootImpl.mWindowAttributes.token`、`Window.attributes.token` 改成桌面 Activity 令牌（`desktopToken`），不再只换 `mParams` 副本。
- **车机端登录二维码**：手机测试包之前用 `--no-carlink` 构建，缺 CarUI 的 GBL 引擎层（`libAutoDice.so` 等），`:carlink` 进程起不来。带 CarUI 构建后还需处理资源标记：旧版 `--no-carlink` 运行时 `CarLinkEngine` 会留下空的 `.ready` 标记，升级后跳过 `blRes` 解压导致 `initBaseLibs` 返回 8。修复：`ensureEngineAssets` 用 `lastUpdateTime:versionName:blRes 条目数` 做版本戳，并确认 `EhpConfig.dat` 已解出才跳过。

手机实测（16:29，已解锁验证）：主进程/`:locationservice`/`:carlink` 重定向均生效，冷启动与带 `CAR_LINK` 动作冷启动均正常，锁屏再解锁不复现栈溢出，`CarLink` 日志出现“已申请二维码”“已收到二维码 … 有效期=300s”，卡片里正常显示“车机端登录”二维码。

2026-12-30 16:58 的旧入口（现已由地图设置和账号弹窗取代）。当时首页左上角搜索按钮右侧新增“用户信息与登录”按钮（`HostedAmapChrome.openAccount`），走高德手机版自己的 `IAccountService`：已登录调 `openUserInfoPage(pageContext)`，未登录调 `openLoginHomePage(pageContext, null)` 打开 `path://amap_bundle_account/src/pages/DefaultLogin.page.js`（“欢迎登录高德”手机号登录页）；右上角原用户按钮仍打开 CarLink 车机端登录二维码。注意手机竖屏锁定、系统把横屏桌面按 globalScale 缩小到屏幕顶部时，NativeActivity 收到的输入坐标是未乘 globalScale 的屏幕坐标而桌面按 2436×1120 逻辑坐标命中，触摸会整体偏移（横屏全屏不受影响）。

2026-12-30 17:15 “点着点着出现高德全屏界面”修复：根因是高德 AJX 页面（`ModuleAmapScreen` / `Ajx3PageOrientationEnum.convertOrientation`）会调 `Activity.setRequestedOrientation(1)` 请求竖屏，旧 smali 把 0/1/6 原样放行，导致 `HostedNaviActivity` 的 requestedOrientation 变成 PORTRAIT，系统把显示旋转成竖屏（旋转历史出现 `ROTATION_90->ROTATION_0 SCREEN_ORIENTATION_PORTRAIT`），桌面/托管窗口掉出横屏布局，表现为偶现高德全屏界面、竖屏顶部兼容缩放和触摸偏移。修复：`HostedNaviActivity.smali` 的 `setRequestedOrientation` 一律以 `sensorLandscape = 6` 调 super；`HostedCard.onActivityPreCreated` 只要组件是托管子类就接管（不再依赖可能过期的 OWNER extra）；`onActivityPostCreated` 对 `NewMapActivity`/`SchemeHandleActivity` 把 intent 转交托管实例后 finish，当时其余本包 Activity 一律 finish（后续已为账号与交互验证窗口保留正常生命周期） 并记录“已拦截高德独立页面 <类名>”。手机验证：启动后 display 为 2436×1120 横屏，HostedNaviActivity orientation source=SENSOR_LANDSCAPE，打开登录页屏幕保持横屏，触摸正常。

2026-12-30 19:30 C518 车机两个问题的修复与验证：

- **搜索页无法唤起输入法**：托管界面承接焦点的透明主窗口原来用 `TYPE_APPLICATION` 添加，而 `HostedNaviActivity` 自己没有交给系统添加主窗口；WMS 的 `AppTransitionController.getAnimLp()` 取不到主窗口布局参数，`AppTransition.loadAnimation` 在布局时抛空指针，导致 `HostedShade` 与输入法窗口无法完成显示、`imeInputTarget` 落在桌面窗口上，`ImeAnchor` 一直不是 IMM 的 served view。修复：`HostedCard.attachShade` 把透明主窗口改成 `TYPE_BASE_APPLICATION`，窗口管理器把它当作该 Activity 的主窗口，切换动画、IME 目标和输入法连接恢复正常。验证：点击搜索按钮后 `mServedView=ImeAnchor`、`mServedInputConnection` 指向 `AjxEditText`、`mInputShown=true`，键盘正常弹出。
- **首次启动权限窗口消失、出现粉色 BACK 页、之后地图点不动**：由两件事叠加造成。1) 车机上 `android.car.permission.CAR_SPEED` 是 dangerous 权限且归在位置权限组，`VehicleService.start` 在桌面启动时请求它弹出系统权限页，同时 `HostedCard` 立刻拉起 `HostedNaviActivity`，同一任务里的新 Activity 把权限页顶掉后，权限页的全屏基础窗口仍留在任务中拦截所有触摸，所以重进也无法点地图，只能强制结束桌面；修复：`DesktopActivity` 统一发起并记录未完成的运行时权限请求，`HostedCard.launchIfReady` 在权限页返回前不启动托管界面，结果回调后再继续。2) 高德首次同意隐私后 `NewMapPresenter$c.run` 读到 `shortCutHasShown=false`，调用 `ShortCutUtil.addMainShortCut` 请求固定桌面快捷方式，系统拉起原厂桌面的 `AddShortcutActivity`（无内容、只剩左上角 BACK 的粉色页），把同时弹出的高德位置权限页盖住；修复：`HostedNavi.prepare` 提前在高德 SharedPreferences 写入 `shortCutHasShown=true`，跳过添加桌面快捷方式。车机清数据首装实测：启动时系统权限页稳定显示并等待选择，选择后进入高德隐私页；同意隐私后位置权限、通知权限弹窗依次正常显示，不再出现粉色 AddShortcut 页；授权后首页可点击，搜索可唤起键盘。
