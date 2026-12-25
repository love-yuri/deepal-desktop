# Pixel Journey DSL 重构验收记录（2026-12-19）

本次验收只使用移除 `deepal.painter` 后重新构建的程序。`src/` 不再直接使用 `Canvas`、`paint()`、手写触摸命中或强制刷新。`Deck` 等组合控件仍会按可用空间布置子控件，控件的绘制、事件分发、按压反馈和浮层由 Pixel Journey 负责。采用按需整窗绘制，未引入局部重绘。

## 已执行

- `build-win.bat`：Windows Release 链接成功，启动 `output/windows/deepal-desktop.exe`，以 2560×1300 和 2560×1440 客户区截图。
- `build-android.bat`：Android API 34、arm64-v8a 构建成功，`output/android/deepal-desktop.apk` 通过 APK v3 签名校验。已核对 `classes.dex`、原生库、资源、`ANativeActivity_onCreate` 和两个 JNI 导出。Pixel Journey 的 Android 默认后端为 OpenGL ES 3，原生库依赖 `libEGL.so` 和 `libGLESv3.so`。
- `javap -p -s`：`publish(IIIIII)V`、`setMapEmbedded(Z)V`、`placeMap(IIIIZ)Z`、`launchMap()Z` 与原生桥一致。
- APK 内含 55 张 PNG。与项目资源相比只排除了 `map-light.png`、`map-dark.png` 两张桌面预览图。Android 不用预览图模拟导航。
- Windows 输入回放：时钟切换明暗和还原；空调、音量、应用列表；大灯与顶栏联动；点击分隔条与三点菜单；音乐全屏、1:2、车控全屏、从车控全屏打开音乐队列；选曲、暂停与继续、收藏、拖动进度；左分隔条吸附至 2:1、主页、顶部换位及高度变化。21 张截图汇总在 `output/qa/sheet.png`。
- Pixel Journey 的 `mouse_dispatch_test` 和 `graphics_test` 通过。新增 `dsl_touch_controls` 覆盖设计宽度换算、卡片内对齐、复合按钮、滑杆取消、拖动阈值与起始区域、失焦回滚、非布尔组合属性、模态弹层复用与 Esc。
- 未通过全套测试构建：原有 `test/title_bar_test.cppm:31` 仍调用私有、非静态的 `Application::init`（MSVC C2248、C2352），不在本轮改动范围。

## 截图对比

本机 `output/qa/compare-light.png`、`output/qa/compare-dark.png` 上半为设计稿，下半为 Windows 运行截图。原尺寸截图为 `verify-light.png` 和 `verify-dark.png`。对 2560×1300 全图逐像素比较，未屏蔽地图、文字或控件。指标是这次截图的颜色偏差，不是功能完成率。

| 主题 | R / G / B 各通道平均绝对误差（0–255） | 三通道偏差均不超过 15 的像素比例 |
| --- | ---: | ---: |
| 日间 | 4.67 / 4.12 / 3.53 | 95.54% |
| 夜间 | 3.84 / 3.86 / 4.18 | 95.67% |

主要差异：按 L06 需求将充电口换成大灯；字体与字距、阴影、预览浮层、渐变方向和运行中播放秒数与静态设计稿不完全相同。

按钮按压缩放至 0.93，过渡 160 ms。分屏吸附时长 460 ms，位置曲线 `cubic-bezier(.2,1.34,.34,1)`。在 `verify-splitter-120ms.png` 与 `verify-splitter-650ms.png` 的 y=610 处，分隔条中心从约 x=1695 回到 x=1692。文件名标记回放脚本松手后的等待时长，不是呈现时间戳。抽帧只核对过渡方向和最终布局，不能证明逐帧一致或实车帧率。

## 仍需真车验收

本轮 `adb devices` 没有在线设备。未验证 APK 在 L06 的首次启动、中文字体、系统栏高度、GPU 帧时间、真实多点触摸、授权车况和跨应用中屏。静态检查及 Windows 结果不能替代车机验收。驻车操作步骤见 `vehicle-api.md` 和 `map-host.md`。首次验证保留原厂默认桌面，确认返回路径后再测试 HOME。

## 底栏设置与拖柄独占（2026-12-19）

- `build-android.bat`、`build-win.bat` 均通过；`mouse_dispatch_test` 全部 78 项通过，新增 `drag_handle_capture` 验证按下拖柄后独占指针、忽略其它控件的悬停/滚轮/按键、松开释放以及轻点仍触发 `clicked`。
- API 33 平板横屏 2560×1600，ADB 安装新 APK 后核对：
  - 车辆卡片右上角不再显示门锁状态。
  - 底栏应用入口在“全部应用”右侧新增齿轮设置图标；点击打开标题“设置”的空面板，内容为“设置项尚未接入”，关闭钮可退出。
  - 三点拖柄按下时的反馈胶囊缩小为 88×60，居中于原 168×88 触控区。
  - 按住三点后包含明显垂直漂移的右向左拖动仍持续跟随到松手；拖动期间底下的其它卡片和控件不显示悬停反馈。松手后正常吸附换位，轻点三点仍打开“分屏布局”菜单，分隔条拖动仍正常。
- 以上平板测试由 ADB 注入触摸事件完成，尚未覆盖真实手指、鼠标和实车屏幕。

## Wi-Fi 面板、五入口底栏与挡位色（2026-12-20）

- `build-win.bat`、`build-android.bat` 通过；`WifiRulesTest` 通过，覆盖扫描去重排序、当前连接兜底行、开放/加密/企业网络分类和 WPA 口令长度与字符校验。
- Windows 设计预览以 `DEEPAL_DARK` 切换日夜，核对并截图：未选中 Wi-Fi 时右侧显示“选择一个网络”；选中 WPA2 网络后显示输入框、字母/符号键盘与禁用态“连接”；输入 8 位后“连接”切为主按钮；桌面演示连接成功回写当前卡片与列表“已连接”；开放网络无需密码；少于 8 位时显示红色错误行；遮罩点击可关闭。截图保存在 `output/qa/wifi-final-light-*.png` 与 `output/qa/wifi-final-dark-selected.png`。底栏仅保留车辆、导航、音乐、设置、全部应用五个图标；点击设置仍打开空设置面板；未选中挡位保持次文字色，P 挡使用红色胶囊底和加粗放大字。
- C++ 面板仅在平台快照 revision 变化时更新属性，键盘方向和明暗由属性绑定重绘，无周期性强制刷新。密码在提交成功后、关闭面板时和重新打开时清空。
- 2026-12-20 Wi-Fi 修订初版（SHA-256 `f0dd66cbef43875d95a052012840c5e96585cbec29d1362321de68f96ce41567`）经 `adb push` 与 `pm install -r` 安装成功；随后包含此修订的新构建继续覆盖安装（见下节，当前车机 `base.apk` 为 `9a4ee8d90c4098c79e7c2c6e302163e849d5f0a43a48d9bb763c365ba5fe46be`，`lastUpdateTime` 13:30:32），原有数据保留。
- 2026-12-20 13:32 在驻车（P 挡，车速 0 km/h）实车核对当前安装包：桌面底栏第 4 个设置入口显示为灰色渐变圆角应用图标；点按顶栏 Wi-Fi 打开自绘面板，当前连接卡片显示“琳”和 IP `10.95.223.199`，附近网络首行为“琳 / WPA2 加密 · 已连接”。系统 `WifiManager` 连接信息与网络能力快照共同作为 SSID 来源，扫描结果未包含当前网络时也会补入已连接行；截图见 `output/qa/android-car-wifi-panel.png`。核对后已关闭面板并返回原导航界面，未改动车辆 Wi-Fi 连接。
- 第二轮反馈修订：设置图标按小米 SU7 车机设置图标重做为冷灰蓝渐变圆角底、白色三辐齿轮（细齿环和同色中心轮毂），不加白色描边；附近网络中的已连接项常驻蓝色背景和强调文字，并保留“已连接”文字。扫描结果的 RSSI 原先把 dBm 直接当作 0–4 格数导致全部截成 0 格，现由 `WifiRules.signalLevel` 按 5 级阈值换算，当前连接也用同一规则；`WifiRulesTest` 增加 -33/-55/-66/-85/-100 dBm → 4/3/2/1/0 的断言并通过。
- Windows 预览 `output/qa/wifi7-light-open.png` 核对新的 SU7 风格设置图标、已连接行蓝色背景以及列表信号格数；`output/qa/wifi7-light-main.png` 为主界面日间预览。当前安装的 `output/android/deepal-desktop.apk`（SHA-256 `b60e20f25495c026034e1bc75eafb881a21e78447a9eb78a76523367fac19e65`，`lastUpdateTime` 2026-12-20 14:20:09）与本地产物一致，实车主界面截图 `output/qa/android-car-app-main5.png` 确认底栏第 4 个设置入口为新的灰蓝底白齿轮图标。
- Android 扫描面板的信号格数映射由单元测试和 Android 构建覆盖；本轮车机同时存在其它前台/输入操作，未取得 Wi-Fi 面板的可靠实车截图，驻车复测时需确认列表信号格数、已连接行蓝色背景与 SSID/IP 显示。
- **未在实车执行连接其它 Wi-Fi、输入密码或权限授权弹窗**；连接回调、系统确认弹窗和 WPA2/WPA3 兼容性仍需在驻车时连接真实热点验收。Windows 演示网络与演示连接不编入 Android APK。

## 空调预测态与 2 秒读回核对（2026-12-20）

- `build-win.bat`、`build-android.bat` 通过；`android/test/L06ClimateTest.kt` 通过，覆盖界面目标值换算、范围与权限检查、离线状态，以及不等待读回即返回成功。Android Car 后备路径把 VHAL 温度步长随读回快照发布，界面预测按同一步长跳动。
- Windows 预览通过窗口消息点击底栏风扇打开双区空调，再点击主驾升温。点击后即时截图 `output/qa/climate-click-immediate.png` 显示 24.0°，标题仍为“主驾”而非“主驾 · 只读”，右上仍为“车外 26°C”而非等待或回读提示；1.6 秒后的 `output/qa/climate-click-confirmed.png` 保持一致。2 秒超时回退与错误提示未使用演示数据触发，需在车机断开或未回报时核对。
- 新 `output/android/deepal-desktop.apk` 经 `adb push` 和 `pm install -r` 覆盖安装成功，`firstInstallTime` 保留。安装后 `base.apk` 与本地 APK 的 SHA-256 均为 `9a4ee8d90c4098c79e7c2c6e302163e849d5f0a43a48d9bb763c365ba5fe46be`，`lastUpdateTime` 更新为 2026-12-20 13:30:32。
- 未在实车点按空调，避免改动车辆当前空调设置；实车预测、回退和错误提示需在驻车时按 `vehicle-api.md` 核对。

## 顶栏分区与右侧间距（2026-12-20）

- `build-win.bat`、`build-android.bat` 通过。Windows 截图 `output/qa/range-card.cpp.png` 与 C518 2560×1440 截图 `output/qa/android-range-card.png`（顶栏裁切 `output/qa/android-range-card-top.png`）核对：左侧依次为头像、P/R/N/D 挡位、续航卡片、大灯，续航卡片上层为发动机图标、“剩余”和里程，下层绿色线表示电量百分比，轨道表示剩余部分；右侧记录仪只保留图标，依次为 5G 与信号、Wi-Fi、蓝牙、通知，分隔线后为时间和天气。两组之间保持大块空白。
- 右侧 88×88 Wi-Fi 和通知触控区保留命中范围，间距收紧到 20，并用 23 单位负边距收回透明留白；头像、Wi-Fi 和通知的可点区域仍为 88×88。
- 2026-12-20 构建的 `output/android/deepal-desktop.apk` 经 `adb push` 和 `pm install -r` 覆盖安装成功，`firstInstallTime` 保留 2026-12-19 09:31:42，`lastUpdateTime` 更新为 2026-12-20 14:20:09。安装后 `base.apk` 与本地 APK 的 SHA-256 均为 `b60e20f25495c026034e1bc75eafb881a21e78447a9eb78a76523367fac19e65`。
- 车机 ADB Shell 需要厂商调试口令；本次只做只读取证与安装，未修改原厂默认桌面。

## 性能监控（2026-12-20）

- Windows 2560×1300 日间预览打开浮窗，将它拖至地图上方，再从窗外打开和关闭设置。向右下拖至底栏时，浮窗停在内容区边界，点关闭钮可收起。2560×1440 夜间预览验证再次点底栏仪表图标关闭。截图见 `output/qa/perf-*.png`。
- C518 保留数据覆盖安装成功，已核对本地 APK 和已安装的 `base.apk` 的 SHA-256。本次内存分项构建的 SHA-256 为 10bd32caac83c96d668f95c739951e598c15f9b9a4cedfa5c50646b15e115bc7。未在车机上操作浮窗，内嵌应用的触摸转发、系统返回和浮窗端到端读数仍待驻车核对。
- Windows 静态地图各 3 轮、每轮 6 秒。进程 CPU 周期计数中位数从关闭时约 32 万周期/秒增至开启时约 165 万周期/秒。仅反映此预览场景，不用于推算车机的帧率变化。
- C518 用 APK 内的包匹配及 RSS 读取代码对桌面和导航做只读抽测。首轮 13.629 ms，随后两轮 0.564 ms 和 0.258 ms。以上仅含进程查询和读取，不含浮窗渲染、标签加载和助手通信。CardRssTest 覆盖单位、缺失值、UID 校验、用户隔离、进程去重与部分读取失败。

## 默认导航全屏、三指分屏与车速卡片（2026-12-20）

- 布局：`Split` 默认收敛为只显示 `Map` 的全屏布局；`Mode::WideRight` 的两栏宽度改为 `{744, 1728}`，对应左侧车辆卡片占一格、右侧导航占原中右两格。`Deck::home()` 在没有外部应用时回到导航全屏；打开外部应用前保存当前布局，关闭后恢复。
- 手势：`DisplayCard::route` 在卡片已捕获首指后，第三指按下时向应用发送 `ACTION_CANCEL`，再按三指平均位移识别横向滑动，阈值 96 设计单位且横向位移需大于纵向的 1.2 倍。向左切换到上述车辆卡片 + 两格导航布局，向右回到导航全屏；布局菜单、弹层、外部应用卡片和吸附动画期间不触发。Windows 构建不包含该 Android 分支。
- 车速：`VehicleData` 新增 `speed_kph`。Kotlin 优先读取原厂虚拟车 `SENSOR_TYPE_CAR_SPEED`（828375554，Float，按 km/h 取整，仅接受 0–400），后备读取 Android Car `PERF_VEHICLE_SPEED_DISPLAY` / `PERF_VEHICLE_SPEED`（按定义由 m/s 乘 3.6），并新增 `CAR_SPEED` 运行时请求和清单声明。车辆卡片左上角由续航/电量改为车速和 `km/h`，无效读数显示 `--`。
- 构建与实车：Windows Release 与 Android arm64 APK 均构建成功；14:09 通过 `adb push` + `pm install -r` 覆盖安装 SHA-256 `6a8365299995343c9889fca090741809fb158e6d9551f37244f9873311a62584`，核对已安装 `base.apk` 哈希一致。C518 2560×1440 的 `output/qa/android-nav-fullscreen-default.png` 确认默认进入导航全屏且不再出现竖屏虚拟屏的底部黑边，`output/qa/android-nav-layout-menu.png` 确认导航卡片三点仍能打开分屏布局菜单。
- 14:22 在后续构建（已安装 `base.apk` SHA-256 `fff66d0641994eaeb8bdd2ecfa0c6165f94b5c0d1c1db946cc5ba1429e3f43db`，与本地产物一致，源码包含本次改动）上从布局菜单选择“右侧大窗”：`output/qa/android-nav-vehicle-split.png` 确认左侧车辆卡片宽 744、右侧导航占 1728，车辆卡片显示车速 `0 km/h`（P 挡），顶栏续航卡片仍显示剩余 311 km。后续构建由并行会话覆盖安装。
- 未完成：三指左滑/右滑的手势识别本身尚未在实车用真实三指或注入多指事件核对，本机 `input tap` 只能模拟单指；目标布局和车速卡片已通过布局菜单路径核对。驻车复测时需确认从导航卡片起手的三指左滑进入车辆卡片 + 两格导航布局、三指右滑回到导航全屏，且拖动/点击导航应用时不会误触发。
- 14:29 车速字号反馈：数值由 100 调整为 180，单位由 36 调整为 48，二者间距改为 10，区块高度 210。Windows Release 构建通过；包含本次改动的 Android 构建由并行会话产出并覆盖安装，安装后 `base.apk` 与本地 APK 的 SHA-256 均为 `bb29093120782044115ce560de038200b0edbbf530a510a022cdc1d8af96dadf`，驻车 P 挡下 `output/qa/android-nav-speed-large.png` 核对车辆卡片显示大号 `0 km/h`，未遮挡快捷操作和行程区。
- 14:40 车速排版按 `$apple-design` 再优化：数值改为数据字体 144 粗体，单位改为 42 粗体并使用次文字色，间距 12、区块高度 184，二者在行内垂直居中。Windows Release 与 Android APK 构建通过；本地与已安装 `base.apk` 的 SHA-256 均为 `cf3e7a35e6cc10007d296beae2983dc11994e6797e1b9fb926ed730e9723edea`。C518 2560×1440 截图 `output/qa/android-nav-speed-refined.png` 核对数值暗像素中心 y=230.0、单位 y=230.5；单位在车辆卡片日间背景 `#D9E8F8` 上对比度 6.27:1，夜间渐变最浅端 `#537199` 上 3.24:1（42 粗体按大号文字 3:1 达标）。

## 顶栏右侧图标反馈尺寸（2026-12-20）

- 顶栏 Wi-Fi 与通知保留 88×88 触控区和 20 间距；可见底色改为居中的 56×56 圆形（半径 28，只比 42×42 图标外扩 7）。原型 `design/cockpit.css` 的悬停底色改用按钮 `::before`，原生由 Pixel Journey `ButtonStyle::visual_inset` 缩小背景与边框，`tap()` 新增 `inset` 参数并只用于右侧 Wi-Fi、通知，头像不变。
- `build-win.bat`、`build-android.bat` 通过。APK SHA-256 `de958ca27fe97708b249bb482f76620872f7fe18b6023b1eda2cf084f61afd1e` 经 `adb push` 和 `pm install -r` 覆盖安装成功，安装后 `base.apk` 哈希与本地一致；`firstInstallTime` 保留 2026-12-19 09:31:42，`lastUpdateTime` 为 2026-12-20 14:55:25。
- 本轮未在实车截取按住期间的顶栏底色，也未取得 Windows 预览的稳定悬停截图；56×56 圆形底色与 88×88 命中范围需在驻车时目视确认。

## 系统点击音效（2026-12-20）

- `tap()`、应用格子、页码圆点和未进入拖动的分屏拖柄在点击动作前调用 `click_sound()`；Android 宿主 `clickSound()` 调用 `AudioManager.playSoundEffect(AudioManager.FX_KEY_CLICK)`，由 AudioService 按系统 `sound_effects_enabled`、系统流静音和系统音效资源（本机 `dumpsys audio` 显示 SoundEffects 加载 `Effect_Tick.ogg`）处理，桌面不另设开关或音效文件。Windows 构建为空操作。空白遮罩、拖动、取消和禁用控件不触发。
- `build-win.bat`、`build-android.bat` 通过。本轮 15:23:03 产出的 APK SHA-256 `1f6ac1c6ca2251b5bcaf9610628398addafc5510affb9b1e62e0a74a2f352bb7` 经 `adb push` 和 `pm install -r` 覆盖安装成功（`lastUpdateTime` 为 2026-12-20 15:23:55），安装后立即核对的 `base.apk` 哈希与本地一致，`firstInstallTime` 保留 2026-12-19 09:31:42。随后并行会话继续构建并覆盖安装新包（15:29:51 安装的 `base.apk` SHA-256 `fdaba3a42df89bc287680ee713d46f5b42781b7e16be8a0de56172b228a6a8e3`，其 DEX 含 `clickSound`）。
- C518 2560×1440 驻车 P 挡、系统 `sound_effects_enabled=1`：注入点按设置入口（1430,1360）后设置面板打开，`dumpsys media.metrics` 同步新增 `audio.track.79` 的 `callerName=soundpool, event#=start`（15:27:56.979）；此前点按头像也在 15:25:17.853 新增同类事件，截图 `output/qa/android-click-settings-test.png`。点按空白遮罩关闭面板后未出现新的音效轨道事件。日志无 JNI 异常或崩溃；测试临时切换的设置已恢复为 `sound_effects_enabled=1`。上述有效核对在并行覆盖安装前的 `1f6ac...` 安装上完成。
- 未完成：车机本轮同时存在其它前台和输入操作，关闭 `sound_effects_enabled` 的实车对照未取得可归因于桌面的结果；系统提示音关闭与系统流静音由 `AudioManager.playSoundEffect(int)` 交给 AudioService 按设置检查。驻车复测时需用耳朵确认点击声可听、关闭系统提示音后点按动作正常且静音，并复测应用格子、页码圆点、分屏拖柄和 Wi-Fi 键盘按键的点击音效。

## Android 音乐卡片读取系统媒体会话（2026-12-20）

- 数据来源与权限：新增 `android/kotlin/AndroidMedia.kt`、`android/kotlin/MediaArt.kt` 和 `MediaNotificationService`。获得系统“通知使用权”后，每 500 ms 通过 `MediaSessionManager.getActiveSessions` 读取活跃会话；优先播放中，其次暂停中，再按最后位置更新时间和非系统包选择。歌名、歌手、专辑、时长、播放状态、进度、`USER_RATING` 和权限状态经 JNI 写入 `src/services/media_data.cppm`，原生界面线程每秒读取缓存，不做阻塞访问。封面优先使用会话内嵌位图；没有或分辨率较低时，后台从 `ALBUM_ART_URI`/`ART_URI` 读取本机内容或 https 图片（QQ 音乐按同一专辑 ID 请求 500×500 高清图），读取期间先显示内嵌位图或播放应用图标，成功后替换；两者都没有时显示中性占位，不使用演示歌曲。没有权限或无会话时分别显示授权提示和“打开音乐”，不沿用旧歌曲。
- 交互：保留 Windows 音乐卡片的头部、封面、歌名/歌手、进度和传输行布局。播放/暂停、上一首、下一首和拖动进度直接调用 `MediaController.TransportControls`，不先改界面；收藏心形只在会话声明 `ACTION_SET_RATING` 时显示，点按只下发 `setRating`。Android 不提供随机/循环切换，传输行左端保留同宽占位；右下角入口打开已安装的音乐应用。`DesktopActivity` 新增 `mediaCommand`、`mediaSeek`、`openMediaAccessSettings`，Cockpit 处理 `@mediaAccess`。
- 构建与安装：`build-win.bat`、`build-android.bat` 通过。最终 `output/android/deepal-desktop.apk` SHA-256 为 `f48b1e79ede5fdd7dd762d00755cc16df2d62144e7a756b7e501d2fd8e387956`，经 `adb push` 和 `pm install -r` 覆盖安装成功（`lastUpdateTime` 2026-12-20 16:04:32，`firstInstallTime` 保留 2026-12-19 09:31:42），安装后 `base.apk` 与本地 APK 哈希一致。测试车机通过 `cmd notification allow_listener dev.deepal.desktop/.MediaNotificationService 0` 授予通知使用权，`enabled_notification_listeners` 保留原厂监听并包含本应用。
- 实车核对（C518 2560×1440，驻车 P 挡，QQ 音乐）：`output/qa/android-music-card.png` 显示真实歌名、歌手、专辑封面、总时长、已播放时间和播放状态；暂停/继续时 `android-music-paused.png`、`android-music-resumed.png` 与 `PlaybackState` 一致；上一首/下一首验证 `android-music-previous.png`、`android-music-next.png`；点按进度条后 QQ 音乐位置跳到约 01:59，截图 `android-music-seek.png`。撤销通知使用权后 `android-music-permission.png` 显示授权提示，点按“去授权”打开系统通知访问权限页（`android-music-auth-open.png`），重新授权后 `android-music-restored.png` 恢复卡片。
- Windows Release 构建通过，宿主机启动预览确认音乐卡片仍显示演示曲库的封面、歌名、进度与传输按钮；宿主机当前屏幕为 2048×1280、客户区 2048×1040，未重新取得完整 2560×1300 客户区截图。
- 未完成：未在实车验证无活跃会话状态（需停止当前音乐播放）、点按收藏心形后的 `USER_RATING` 回报，以及“随机/循环”切换；这些路径只做了代码核对，需驻车复测。

## 顶栏转向灯/智驾、挡位间距与自充电起行程（2026-12-24）

- 需求：状态栏显示转向灯与智驾状态；挡位向头像收近；左屏底部改为自充电起里程与电耗。原厂底部“补能后行驶”卡片的数据获取方式取自 `桌面.apk` 的 `com.adayo.apacard.data.Presenter`、`SubViewCharge` 和 `com.tinnove.polymericservice`：注册能力码 1108、事件号 6001 的事件监听，登记同名别名，并以能力码 1101 的通用信号方法 1044 刷新初值；后续数值由事件 Map（`result_params_alias`/`result_params_value`）推送。按同一接口、Parcel 布局和别名在 `android/kotlin/vehicle/Polymeric.kt` 实现只读客户端（事件回调驱动，1 秒任务仅做连接看门狗）；原虚拟车行程三项（826279312/826279313/826279375）不再读取。转向灯与 ACC/IACC/NCA 指示灯从 Android Car `ID_IP_CLUSTER_WARN_ICON_INFO`（692073946）区域 30/31/64/65/68 回调解码，规则取自 SystemUI `ClusterWarnIconInfo`、`ParkingBrakeWarnInfo`、`IDASInfo`；原 C++ 属性 `trip_km`/`minutes`/`consumption` 替换为 `charge_km`/`charge_consumption`，新增 `turn_left`/`turn_right` 与 `smart_mode`/`smart_tone`。
- 设计：`design/index.html`、`cockpit.css`、`tokens.css`、`icons.js` 和 `assets/icons/` 先更新，按 `$apple-design` 的 accessibility/color/typography/layout/feedback/icons/dark-mode 规则检查：状态栏左侧依次为头像、挡位、续航、大灯、左右转向灯、132×48 智驾胶囊；挡位负外边距 -16 后与头像的可见间距为 28，与其它分组一致；左侧底部两列为“自充电起里程”和“自充电起电耗”。新图标为 24 单位矢量，征程箭头为实心箭头，智驾为方向盘线稿；未知态用 42% 不透明度，激活/提醒用文字缩写与绿色/琥珀胶囊共同区分，不只靠颜色。`design/preview-light.png`、`design/preview-dark.png` 与活动态设计截图均已核对；对比度按 `contrast.mjs`：智驾激活 6.56:1（胶囊底 5.45:1）/夜间 11.29:1（7.89:1），提醒 5.90:1（4.94:1）/夜间 10.19:1（7.34:1），转向箭头激活 3.91:1（图标按 3:1）/夜间 11.29:1。设计稿与 C++ 的图标、尺寸、颜色和文案一致。
- 构建与静态验证：`build-win.bat`、`build-android.bat -Abi arm64-v8a -ApiLevel 34` 均通过。最终 `output/android/deepal-desktop.apk` SHA-256 为 `e137a7168777413471b0c69315eb9bbc30f5f90d0d3c5acad5337d6f53191a93`；`classes.dex` 含 `PolymericClient`/`PolymericListener`、两个别名、`CLUSTER_WARN_ICON_INFO`、`smartDrive`、`chargeKm`/`chargeConsumption`/`turnSignal`，`libdeepal_desktop.so` 含 `driveAssist`/`turnLeft`/`turnRight`，APK 内含三张新图标 PNG。
- Kotlin JVM 回归：使用 Kotlin 2.2.21 将全部 `android/kotlin` 与 `android/test` 一起编译并运行，`L06SignalsTest` 与 `VehicleSamplingTest` 均通过；覆盖转向灯 0/1/未知、ACC/IACC/NCA 优先级与绿/琥珀状态、自充电起里程截断与电耗偏移/范围、周期采样只清理车外温度等。
- 未实车验证：本轮 `adb devices` 只有非目标设备 `ee983c22 product:venice model:M261DB`，未推送或安装 APK；按约定不启动 Windows 预览做 GUI 验证。`ID_IP_CLUSTER_WARN_ICON_INFO` 在普通安装包上的可读性与初始回调、`polymeric_service` 的调用鉴权/返回延迟，以及真实转向灯闪烁和 NCA/IACC/ACC 激活/提醒状态，均需在 C518 驻车时按 `vehicle-api.md` 用 `adb logcat -s CarProperties:I VehicleService:I PolymericClient:W` 复核。若任一来源不可用，界面按 42% 未知态/`--` 展示，不影响其它车况。
