# 代码结构与线程

本文描述重构后的结构、数据流向和线程分工。实车数据来源与解码规则见 [vehicle-api.md](vehicle-api.md)，界面规范见 [ui-guidelines.md](ui-guidelines.md)。

## 启动顺序

`src/main.cpp` 只负责登记服务和创建主窗：

```cpp
deepal::register_services();   // 按依赖顺序直接构造并登记全部单例服务
yuri::Application::create([](const Application &app) {
  deepal::MainWindow window;   // 创建主窗并挂载界面
  window.show();
  app.run();
}, { .hide_status_bar = true });
```

- `register_services()` 里按依赖顺序逐个 `new` 并交给注入容器持有：构造顺序就是初始化顺序，前序服务已登记，后续服务构造时即可通过注入取得。服务在构造函数里完成初始化，清理放在析构函数（定时任务句柄等成员随对象自动取消），不需要外部统一 `init()` / `shutdown()`。
- 主窗构造时界面逐项绑定服务的属性，服务写入的值自动更新界面。启动时同步读取一次系统外观，避免首帧使用默认主题。
- Android 上服务全部构造后调用宿主的 `onNativeReady()`，各 Kotlin 服务随即重发当前状态，补上启动竞态期间丢掉的上报。Kotlin 上报经 `dispatcher` 排队，在 UI 事件循环启动后处理。

## 目录

```
src/
  main.cpp                 启动顺序
  app/                     services（组合根）、scheduler（唯一定时入口）、shell_state（弹层/浮窗/轻提示与跨面板动作）、
                           platform（JNI 宿主调用）、native_bridge（Kotlin → native 的唯一入口）
  constants/               layout（设计尺寸、分区、卡片、面板宽度）、style（语义色、字号、圆角）、timing（动画时长、刷新间隔、超时）
  vehicle_control/         vehicle_state、hvac、seat、drive_assist
  services/                appearance、connectivity、media、wifi、apps、map_host、display_card
  views/                   main_window、deck、status_bar、dock、settings_page、sheets（climate_panel、wifi_panel）、popup、split、
                           vehicle、music、navigation、performance
  ui/controls.cppm         车机通用控件：label、icon、tap、close_button、slider，以及随主题切换的 tone/gradient
android/kotlin/
  Native.kt                上报入口；DesktopActivity.kt 生命周期与宿主方法
  MediaNotificationService.kt、CardDisplayProvider.kt、ShellTouch.kt   清单或命令行引用的进程入口类，必须留在根包
  core/                    Workers（线程与调度器）、Channels（通道与键）、Services（启停顺序）、Binder、Appearance
  vehicle/                 CarProperties（共用 Car 回调）、VirtualCar（原厂虚拟车服务及其回调）、Polymeric（原厂聚合服务自充电起信号）、VehicleService、VehicleIds、L06Signals
  hvac/                    HvacService、L06Climate、L06Hvac
  media/  wifi/  status/  seat/   对应领域的服务与纯逻辑规则
  shell/                   ADB 助手、桌面设置应用与持久化、触摸转发、受信副屏、应用目录、卡片内存与恢复、HostedCard（高德同进程托管）、HostedAmapChrome（托管高德首页精简、窄卡密度与首页居中）、HostedNavi（导航直通：程序化起导航、关高德弹窗）
  host_entry.cpp           libdeepal_host：隐藏接口放行、APK 路径重定向、安全库裸系统调用截获
  amap/                    合并包专用 Kotlin（HostFactory 组件工厂、SignatureSpoof 签名改写、carlink/ 手机推送路线的引擎服务与主进程侧）与编译期替身
deepal-amap/                manifest_tool.py（二进制清单 ↔ 文本）、merge.py（合并、重签名、安装校验）
libs/pixel-journey/        ui 库：基础控件、渲染、yuri.ui.capture 调试截图
```

桌面有两种产物，包名都是 `yuri.deepal.desktop`：独立桌面包（`build-android.bat`）和与高德合并的包（再运行 `deepal-amap/merge.py`）。合并包里进程最早的代码是组件工厂 `HostFactory`，它先于高德完成签名改写，再由 `DesktopActivity` 承载桌面；见 [map-host.md](map-host.md#合并包高德同进程托管)。

与车机业务无关的控件（按钮、滑杆、弹层、拖柄、ViewBox、页码圆点等）在 ui 库里；`src/ui/controls.cppm` 只放车机语义的控件（跟随系统主题和字体缩放的标签、图标、点击反馈）。

## 状态与通知

- 每一项状态是服务上的一个 `yuri::ui::Property`，界面用 `map` / `combine` 逐项绑定。没有“整体状态已变化”事件。
- `Property::set` 在值相等时不通知；在非 UI 线程调用时自动投递到 UI 线程。所有平台上报都经 `native_bridge` 走 `set`，所以通知统一切到 UI 线程。
- 需要保持一致的多个值用一条消息传递：一轮空调读回（八项读数、可调位图、步长）、一份媒体会话快照、一份 Wi-Fi 快照。`native_bridge` 在同一个 UI 任务里把它们逐项写入各属性，界面不会看到半新半旧的组合。
- 相互独立的简单值逐项上报：车速、挡位、续航、电量、自充电起里程/电耗、转向灯、智驾状态、大灯、车外温度、智驾原值、连接状态。
- 界面自身的状态（当前面板、弹层开关、性能浮窗、轻提示）在 `ShellState`；跨面板动作用 `ShellAction` 信号请求，由主窗执行。
- 控制失败等一次性事件用 `Signal`，都在 UI 线程发射。

## 服务一览

| 服务 | 模块 | 状态（每项一个 Property） | 来源 |
| --- | --- | --- | --- |
| `VehicleStateService` | `vehicle_control.vehicle_state` | 车速、选挡、当前实际挡位原值、续航、电量、自充电起里程/电耗、大灯、左右转向灯、车外温度 | C518 自充电起数据在连接时读取初值，之后由事件推送，车外温度每秒读取，左右转向灯和其余车况使用属性回调 |
| `HvacService` | `vehicle_control.hvac` | 八项显示值、可调位图、状态说明 | C518 使用原厂空调回调，其他车型使用 Android Car 回调；本地预测 → 读回确认，2 秒超时回退 |
| `SeatService` | `vehicle_control.seat` | 无（目前只打开原厂座椅设置） | — |
| `DriveAssistService` | `vehicle_control.drive_assist` | 九项智驾与巡航属性的原值、顶栏智驾模式/色调 | Android Car 属性回调；原值含义待实车验证；顶栏状态由仪表 WarningIcon 解码，不直接绑定原值 |
| `AppearanceService` | `services.appearance` | 日夜、关闭动画、字体缩放 | 启动时同步读取一次，之后由配置变化推送 |
| `ConnectivityService` | `services.connectivity` | Wi-Fi、蓝牙音频、蜂窝制式与格数、记录仪 | 系统回调；C518 蜂窝格数与记录仪状态低频读取 |
| `MediaService` | `services.media` | 授权、可用、标题、歌手、专辑、应用、播放中、时长、位置、速度、动作、收藏、封面 | 媒体会话回调；进度每 30 秒校准 |
| `WifiService` | `services.wifi` | 支持与否、开关、权限、扫描中、已连接、定位、连接进度与结果、当前网络与 IP、附近网络 | 系统广播与网络回调，一条二进制快照 |
| `AppService` | `services.apps` | 分屏应用的出画状态 | 平台上报；目录、图标、内存按需读取 |
| `MapService` | `services.map_host` | 系统地图是否已嵌入 | 平台上报 |
| `SettingsService` | `services.settings` | 导航引导条、系统状态栏、原车车速悬浮控件、开机自启动开关，当前默认桌面包名 | Kotlin 持久化并应用平台设置后上报实际状态；默认桌面由本机 ADB 写入 HOME 角色并回读；Windows 只切换本地预览状态 |
| `ShellState` | `app.shell_state` | 当前面板、弹层、设置页、性能浮窗、轻提示 | 界面自身 |

Windows 预览在服务构造函数里写入设计稿数值，不编入 Android。

## Kotlin → native 上报协议

Kotlin 只通过 `Native.kt` 的六个 `publish*` 上报状态，`postFrame` 单独投递卡片帧通知（它是事件，携带 Java 对象）。`channel` 与 `key` 的数值在 `core/Channels.kt` 和 `src/app/native_bridge.cppm` 各有一份，改动时一起改。

| channel | key | 类型 | 内容 |
| --- | --- | --- | --- |
| APPEARANCE | FLAGS | Int | bit0 深色，bit1 关闭动画，bit8 起字体缩放百分比 |
| VEHICLE | SPEED / GEAR / CURRENT_GEAR / RANGE_KM / BATTERY / CHARGE_KM / CHARGE_CONSUMPTION / LAMPS / OUTSIDE / TURN_LEFT / TURN_RIGHT | Int / Float | 单项状态；GEAR 为 VehicleGear 位值，OUTSIDE 以 `Int.MIN_VALUE` 表示未知，CHARGE_KM/CHARGE_CONSUMPTION 为自充电起里程（km）与电耗（kWh/100km），TURN_LEFT/RIGHT 为 -1 未知、0 关闭、1 点亮 |
| DRIVE_ASSIST | 1–9 | Int | 九项属性的原值，-1 表示不可用；非整数只写日志 |
| DRIVE_ASSIST | SMART_MODE / SMART_TONE | Int | 仪表 WarningIcon 解码的智驾模式（-1 未知、0 未激活、1 ACC、2 IACC、3 NCA）与色调（0 中性、1 激活、2 提醒） |
| HVAC | ROUND | Int[17] | 八项读数、可调位图、八项步长 |
| HVAC | DIAGNOSTIC | String | 不可用原因或连接说明 |
| HVAC | ERROR_TARGET + 项序号，然后 ERROR_MESSAGE | Int，String | 一条控制失败分两次上报，native 只对仍在等待该项该目标值时回退 |
| MEDIA | SESSION | Blob | 大端：版本、授权、可用、播放中、时长、位置、速度、动作、收藏，随后六个长度前缀 UTF-8 字符串 |
| MEDIA | ARTWORK | Blob | 长度前缀的封面键 + 编码图片；只在换歌或换图时发送 |
| WIFI | SNAPSHOT | Blob | 版本化二进制快照（版本、修订号、标志位、连接状态、请求编号、计数，随后五个字符串与网络列表） |
| CONNECTIVITY | STATE | Int[5] | Wi-Fi、蓝牙、蜂窝制式、信号格数、记录仪 |
| CARD | MAP_EMBEDDED / APP_STATE | Int | 地图是否嵌入；分屏应用 1 已出画、2 无法嵌入 |
| SHELL | BACK | Int | 系统返回键：请求关闭最上层弹层或浮窗 |
| SETTINGS | STATE | Int | 设置状态位：bit0 导航引导条，bit1 系统状态栏，bit2 原车车速悬浮控件，bit3 开机自启动 |
| SETTINGS | MESSAGE | String | 设置操作失败提示，一次性事件 |
| SETTINGS | DEFAULT_DESKTOP | String | 当前系统默认桌面包名；桌面列表通过宿主 `desktopList` 同步读取 |

## 线程清单

### native（桌面进程）

| 线程 | 数量 | 职责 |
| --- | ---: | --- |
| UI 线程（Windows 消息线程，Android `native_app_glue` 线程） | 1 | 布局、绘制、输入分发、全部 Property 写入与通知、同步 JNI 调用 |
| yuri 调度器线程 | 1 | 定时器计时，把到期任务转交线程池 |
| yuri 线程池 | 5 | 定时任务转发、封面解码、应用目录与图标加载 |

应用代码不再直接使用 `yuri::timer`，全部定时任务经 `deepal::scheduler()` 登记，回调在 UI 线程执行。

### Kotlin（桌面进程）

| 线程 | 数量 | 职责 |
| --- | ---: | --- |
| Android 主线程 | 1 | Activity 生命周期、虚拟屏与触摸、Wi-Fi 状态机、接收系统回调 |
| `deepal-scheduler` | 1 | 唯一定时来源：只计时并把工作转交目标线程 |
| `deepal-vehicle` | 1 | 车辆与空调的 Binder 读写、事件处理和车外温度采样、聚合服务连接看门狗 |
| `deepal-io` | 1 | ADB、socket、子进程、RSS 采样、T-Box、媒体会话读取 |
| `deepal-art` | 1 | 封面下载与解码 |
| `ShellTouchSender` | 1 | 触摸包发往回环 socket；延迟敏感，保留独立线程 |
| adb 子进程输出读取线程 | 每次 0–2 条 | 随子进程结束（`PrivateAdbServer`，未改） |

重构前 Kotlin 自建的 8 条长期线程（`deepal-vcar`、`deepal-car`、`deepal-merge`、Climate、`deepal-media`、L06Status、`LocalAdb`、`ActivityViewsShell`）合并为上表的前 4 条。业务代码只能用 `Workers.run / submit / every / after`，按 `Worker` 种类投递；服务停止后晚到的回调投递会被丢弃，不会抛异常，Activity 重建时可重新启动。

助手进程（`app_process`，shell 身份）里的 `DvrMonitor` 定时线程和 `DeepalDvr` 日志线程不在桌面进程内，本次未改。

### 回调驱动的状态

车速、仪表 WarningIcon（转向灯、ACC/IACC/NCA 指示灯）与智驾属性（Android Car `onChangeEvent`）、原厂车况与空调属性变化（`IVirturalCarProperty.register`）、原厂聚合服务自充电起里程/电耗事件（`IPolymericEventListener.onEvent`，事件号 6001）、其他车型的 Android Car 标准属性、媒体会话与播放状态、Wi-Fi 广播与网络回调、Wi-Fi/蓝牙/蜂窝制式、系统外观、卡片帧、返回键。

### 仍需周期读取的任务（全部登记在调度器）

| 周期 | 任务 | 线程 | 说明 |
| --- | --- | --- | --- |
| 1 s | 时钟、播放进度、性能浮窗采样 | UI | 只在对应控件可见时执行 |
| 1 s | C518 车外温度和聚合服务连接看门狗 | vehicle | 车外温度含两个有效性标记；聚合服务未连接或断线时重连、登记别名并读初值，数值由事件回调更新。上一轮未完成时跳过本次 |
| 2 s | C518 蜂窝格数与记录仪状态 | io | 这两个接口没有回调可用 |
| 30 s | 媒体进度校准 | io | 仅播放中 |
| 5 s | 媒体授权重试 | io | 仅未获通知使用权时 |

### 退出

- native：服务对象归注入容器所有，进程退出时随容器自动析构；析构函数与成员句柄自动取消各自的定时任务（分屏播放计时、状态栏时钟、性能浮窗采样、空调读回超时、轻提示关闭），不需要手动 `shutdown()`。
- Kotlin：`DesktopActivity.onDestroy` → `Services.stop()`：逆序停止各服务（取消任务、经反射注销 CarPropertyManager 监听、向原厂服务 `unRegister`、注销媒体会话回调与系统广播），上报一轮“未知”，最后 `Workers.stop()` 关闭调度器与工作线程。

## 车辆属性订阅

全部 Android Car 属性共用一个监听器对象，`onChangeEvent` 按 `propertyId` 分发，`onErrorEvent` 报告不可用。

| 属性 | ID | 处理 |
| --- | ---: | --- |
| IP_CLUSTER_SPEED | 557855977 | 截断取整后上报车速 |
| IP_CLUSTER_WARN_ICON_INFO | 692073946 | 按区域 30/31 上报左右转向灯，按区域 64/65/68 的 ACC/IACC/NCA 指示灯解码智驾模式与色调；其余区域忽略 |
| GEAR_SELECTION | 289408000 | 其他车型使用，4/2/1/8 映射为 P/R/N/D |
| CURRENT_GEAR | 289408001 | 只记录并上报原值 |
| ACC_WORK_MODE、IACC_WORK_MODE、ACC_IACCHWA_MODE、ADS_STATUS_INFO、DRIVE_ASSIST_STATUS_FEEDBACK、CRUISE_INDICATE、TAR_CRUISE_SPD、ADS_AUTODRIVESTATE、ADS_NDA_STATUS | 见 `VehicleIds` | 只记录原值日志（`DriveAssist` 标签），整数时上报到 `DriveAssistService`；枚举含义待实车验证，界面不绑定 |

Android Car 在服务就绪和授权结果返回时补订缺失属性。订阅前检查支持清单和已知权限，不调用 getProperty 探测数值。服务断开时清空相关读数。

C518 的电量、续航、选挡、大灯与八项空调只接收原厂回调。Binder 线程解析批量或单项消息中的编号、区域、状态和值，vehicle 线程按字段更新缓存。首次回调前保持未知，订阅失败或静默时不启动轮询。原厂 Binder 断开时清空相应回调值。空调命令只等待回调确认，超时回退不触发读取。

## 调试截图

ui 库的 `yuri.ui.capture` 可以把当前画面导出为 PNG，不依赖系统截图，窗口不需要可见：

```cpp
ui::advance(window);                                   // 无窗口时按帧推进动画
ui::save_capture(window, "output/frame.png", window.background());
```

必须在 UI 线程调用。本次重构的界面回归就是用临时插桩驱动 14 个界面状态、无窗口截图后与基准逐像素比对完成的；插桩已还原。

## 无法在本地验证的部分

- 仪表 WarningIcon `ID_IP_CLUSTER_WARN_ICON_INFO` 的读取权限、区域回调时机与 ACC/IACC/NCA 颜色语义，需实车核对。
- 自充电起信号所用的原厂聚合服务 `polymeric_service` 对普通安装包是否开放，方法 1039/1044 的返回与刷新延迟，需实车核对。
- 九项智驾属性与 `CURRENT_GEAR`：车机是否支持、权限、值类型和含义，只能实车看 `DriveAssist` 日志。
- 原厂虚拟车服务 `register` 对普通签名应用是否生效；回调线程与频率。
- 其他车型的 Android Car 路径（空调订阅、电量合并）：普通安装没有 `CONTROL_CAR_CLIMATE` 授权，C518 上走原厂路径。
- Android 上的 `yuri.ui.capture` 读回结果。
- 实际断开、重连和 Activity 重建时各服务的取消与恢复。
