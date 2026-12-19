# 车辆 SR 画面（SrHost）

## 结论

| 环境 | `SrHost::state()` | 左屏表现 |
| --- | --- | --- |
| 没有安装 `com.tinnove.renderserver`，或它不是系统应用（平板、Windows 预览） | `Missing` | 不发起任何绑定，面板显示"暂时无法显示行车环境" |
| 车机允许绑定，`config_nid` 出帧 | `Live` | 原厂渲染服务渲染的画面叠加在车辆面板里，不显示静态车图 |
| 服务拒绝、返回空绑定、没有实例、15 秒内没有首帧 | `Failed` | 面板显示同一行提示，按 5 / 15 / 30 / 60 / 120 秒退避重试，回到前台时重新获得预算 |

原厂桌面上的 3D 车模和行车环境场景不是桌面自己画的，而是另一个进程渲染后把 `HardwareBuffer` 帧交给客户端。本实现按原厂客户端的同一套 AIDL 协议创建自己的实例，只读取画面。能否绑定交给车机系统裁决，实现不预先判定安装包有没有权限，被拒绝就显示一行提示，不伪装。

服务端 APK 不在 `apks/` 目录里，也没有连接车机。协议取自 `桌面.apk` 里的客户端代码，下面把"已核实"和"待实车确认"分开列出。

## 调查到的事实

来源：`apks/桌面.apk`（`com.tinnove.launcher` 2.3.1.25_beta）用 jadx 1.5.7 反编译，6 个 DEX 共 37,760 个类，产物在 `build/sr-research/jadx/full`。

- **3D 车模所在的桌面**是另一个应用：`com.tinnove.launcher.AppContainerActivity.startCurrentLauncher` 启动 `com.wt.vehiclecenter/.activities.VehicleCenterActivity`（`Constants.CLASS_CAR_LAUNCHER`），附带 `OPEN_3D_VIEW="open"`。`桌面.apk` 里只有它的公共库，没有车模场景的客户端代码。
- **渲染进程**是 `com.tinnove.renderserver/.service.CocosRemoteRenderService`（`ClientRSConstant.PACKAGE_NAME` / `SERVER_NAME`），Cocos 3D 引擎，客户端库为 `com.cocos.remoterender.client.lib.CocosRemoteRenderClient`。桌面清单里有 `<queries><package android:name="com.tinnove.renderserver" /></queries>`，没有为它声明权限。
- **场景配置名**（`ClientRSConstant`）：`default`、`config_car`、`config_apa`、`config_map`、`config_nid`、`config_scene_tran`。其中只有 `config_nid` 和 `config_apa` 在本 APK 里有完整的客户端：`NidCardViewControl`、`APACardViewControl`。
- **已核实的客户端流程**（`CocosRemoteRenderClient`、`ClientRenderControl`、`NidCardViewControl`）：
  1. `bindService(Intent(ComponentName(包名, 服务类名)), 连接, BIND_AUTO_CREATE)`，捕获 `SecurityException`。
  2. 连上后依次 `setClientOffscreenMode(false)`、`createInstance(服务类名, 配置名, uuid)`、`setFactoryCallback`、实例的 `setCallback`、`setRealClientId`、`start`，区域已知时再 `updateClientWindowSize`。
  3. 首帧到来后 `NidCardViewControl.activeCamera()` 发送脚本消息 `SceneControl.AdasCamera = "1"`（经工厂的 `sendToScript`）。
  4. 结束时 `stop`、`destroyInstance(实例)`、`unbindService`。
- **帧的交付**：服务通过回调 `onUpdateHardwareBuffer(HardwareBuffer)` 指定输出缓冲，每帧再发 `onUpdateEGLSync(围栏fd)`、`onWaitClientFinishRender()`，另有心跳和 `onReportError`。
- **原厂的显示方式之一不需要 EGL**：`RenderMode.image` 的 `RSImageView` 用 `Bitmap.wrapHardwareBuffer(缓冲, null)` 封装后直接 `Canvas.drawBitmap`，并在 `onSizeChanged` 里设置 `setScale(1, -1, 宽/2, 高/2)` 竖直翻转。GL 路径的 `uScreen` 矩阵把顶点 y=0 映射到裁剪空间顶端，而这组顶点在 y=0 处采样 `clipRect.bottom`，也就是屏幕顶部取缓冲最后一行、底部取第 0 行：缓冲第 0 行是画面底部，而位图把第 0 行当作顶部，所以位图方式必须翻转。该模式下原厂客户端收到围栏后直接关闭，不插入释放围栏。

## AIDL 协议

描述符与事务号取自 `com.cocos.aidl` 四个接口的反编译结果。工程只用 `kotlinc` 编译 Kotlin，没有 `.aidl` 编译环节，`SrHost.kt` 以 `Parcel` 手写客户端桩和服务桩。

| 接口 | 描述符 | 事务 |
| --- | --- | --- |
| `ICocosBinderFactory` | `com.cocos.aidl.ICocosBinderFactory` | 1 `isValid`，2 `setFactoryCallback`，3 `setClientOffscreenMode`，4 `sendToScript(String,String,byte[],long)`，5 `returnToScript`，6 `createInstance(String,String,String)`，7 `destroyInstance` |
| `ICocosRemoteRender` | `com.cocos.aidl.ICocosRemoteRender` | 1 `setCallback`，2 `start`，3 `stop`，4 `pause`，5 `resume`，6 `onTouchEvent`，7 `updateClientWindowSize(int,int)`，8 `insertReleaseSyncFence`，9 `setRealClientId` |
| `ICocosRemoteRenderCallback` | `com.cocos.aidl.ICocosRemoteRenderCallback` | 1 `onUpdateHardwareBuffer`，2 `onUpdateEGLSync`，3 `onWaitClientFinishRender`，4 `onHeartBeatForRemoteRenderCallback`，5 `onReportError` |
| `ICocosBinderFactoryCallback` | `com.cocos.aidl.ICocosBinderFactoryCallback` | 1 `onScriptEvent`，2 `onScriptReturn` |

本实现只用到前两个接口的 3、4、6、7 和 1、2、4、5、7、9，以及第三个接口的全部事务；不注册脚本回调，不发送触摸，不插入释放围栏。

## 实现

```text
Deck::layout_children ──布局稳定──▶ SrHost::place ──仅变化时──▶ DesktopActivity.placeSr ──主线程──▶ SrHost.kt
Deck::tick ──每秒──▶ SrHost::state ◀──setSrState── SrHost.kt ──▶ Vehicle::set_sr ──▶ 占位提示的显隐
```

- `src/services/sr_host.cppm`：导出 `deepal.sr_host`。`SrHost::place` 缓存最近一次区域，只有变化时才经 `deepal.android_host` 的 `invoke_host("placeSr", "(IIIIZ)Z")` 跨过 JNI；`SrHost::state` 返回 Kotlin 报告的原子状态。`enum class SrState { Missing, Connecting, Live, Failed }` 的编号与 Kotlin 常量一致。Windows 上 `place` 为空实现，`state` 恒为 `Missing`。
- `src/panels/vehicle.cppm`：不再引用静态车图 `l06`。导出 `sr_frame(面板宽, 面板高)` 给出 SR 区域（设计像素）：面板窄于 1100 时宽 704、上边 232；更宽时最宽 1280、上边 150，左右避开续航信息和门锁按钮；底边统一在面板底部上方 424，让出快捷操作区。宽窄两档内尺寸固定，分屏动画期间不会触发窗口缩放。`Missing` 和 `Failed` 时在该区域中央显示一行提示（文字在 `sr_notice` 里，现为"暂时无法显示行车环境"），`Connecting` 和 `Live` 时不画占位。
- `android/kotlin/SrHost.kt`：
  - 附属窗口 `TYPE_APPLICATION_PANEL` 挂在主窗口 token 上，`TRANSLUCENT` 并带 `FLAG_HARDWARE_ACCELERATED`，只有硬件加速的窗口才能绘制硬件位图。窗口始终 `FLAG_NOT_TOUCHABLE`，车辆面板上的触摸全部留给原生桌面。
  - 没有 `com.tinnove.renderserver`，或者它不是系统应用时，不调用 `bindService`，也不创建附属窗口。连接前核对它带 `FLAG_SYSTEM` 或 `FLAG_UPDATED_SYSTEM_APP`，并把签名证书的 SHA-256 写进日志；不写死指纹，因为服务端证书不在手上的 APK 里。
  - 不使用系统桌面里的客户端代码：没有 `createPackageContext`、反射或复制，Binder 桩按接口手写，不涉及 `CONTEXT_IGNORE_SECURITY` 之类的权限绕过。
  - 会话建立与之后发往服务的全部 Binder 调用都在独立线程，服务无响应时主线程不被拖住。
  - 画面用 `Bitmap.wrapHardwareBuffer` 封装，`Canvas.drawBitmap` 等比居中并绕中心竖直翻转；视图按面板圆角裁剪。
  - 每张围栏交给单线程 `poll`，等待写入完成（上限 64 毫秒）后再重绘；只保留最新一张，跳过的立即关闭。
  - 与原厂客户端一样监听 `com.cocos.remoterender.ENGINE_LAUNCHED` / `ENGINE_SHUTDOWN`：引擎就绪时立即连接，引擎关闭时结束当前会话。
  - 日志标签统一为 `SrHost`，状态每次变化都打印名称。

状态与生命周期：

| 事件 | 行为 |
| --- | --- |
| `place(visible=false)`（拖动、吸附动画、分屏菜单、控制弹层） | 附属窗口立即变回近乎透明，会话保持；隐藏满 3 秒才对本实例调用 `pause` |
| `place` 区域变化 | `updateViewLayout` 后把新尺寸经 `updateClientWindowSize` 告诉引擎 |
| `onStop` / `onStart` | 收起画面并 `pause`；回前台按最近一次请求恢复、`resume`，重试预算重新计算 |
| 服务进程退出、绑定失效、空绑定 | 释放会话，报告 `Failed`，退避重试 |
| `SecurityException`（绑定或附属窗口被拒） | 报告 `Failed`，本进程内不再重试，直到下次回到前台 |
| 首帧 | 报告 `Live`，画面淡入 220 毫秒，随后发送 `SceneControl.AdasCamera="1"` |
| `onDestroy` | `stop`、`destroyInstance`、`unbindService`、移除附属窗口 |

## 所需权限与 queries

| 项 | 说明 |
| --- | --- |
| `<queries><package android:name="com.tinnove.renderserver" /></queries>` | 必须，否则目标 34 的应用看不到该包，会被当成"没有服务" |
| `uses-permission` | 不需要新增。触摸不转发，因此不依赖 `INJECT_EVENTS`；清单里现有的该权限只服务于地图宿主 |

## 只作用于本实例的保证

- 工厂级调用只有原厂客户端同样发送的 `setClientOffscreenMode(false)` 和 `SceneControl.AdasCamera="1"`；实例级调用都带着自己 `createInstance` 得到的 Binder，`destroyInstance` 也只释放这一个。
- 不发送 `Adas.StartAdas`、`Apa.*`、`CarControl.*` 等场景或车控指令，不注册脚本回调，因此不会收到也不会响应任何车控请求。
- 附属窗口不接收触摸，原厂场景里的点按、旋转手势都传不到服务。

## 限制与待验证项

以下都只能上车确认，没有车机时无法从 APK 得出结论：

- 服务是否允许本应用绑定。原厂桌面以 `android.uid.system` 运行，服务可能校验调用方或要求签名级权限；被拒时表现为 `SecurityException` 或 `bindService` 返回 `false`。
- `config_nid` 在这台车机上是否存在并出帧。它与 `config_apa` 是仅有的两个在桌面里有完整客户端的配置；`config_car` 只有常量，未启用。
- 画面方向。竖直翻转依据是原厂 GL 顶点缓冲与 `RSImageView` 的翻转矩阵，若实车上下颠倒，删除 `SrView.onDraw` 里的 `canvas.scale` 一行即可。
- 取景。区域尺寸经 `updateClientWindowSize` 告知引擎，引擎按什么规则取景未知；`sr_frame` 的四个数值集中在一处，便于实车调整。
- 背景透明度。原厂 NID 卡片以半透明视图承载，本实现按透明背景叠加在面板的远景之上；若场景自带背景，会显示为圆角矩形。
- 没有释放围栏时服务如何回收缓冲，取决于服务端实现，与原厂 image 模式相同。
- 场景静止时服务可能不再送帧，因此没有做"长时间无帧即掉线"的判断。

## 未采用的路径

- **把 `com.wt.vehiclecenter` 的桌面 Activity 放进虚拟显示器再裁出车模**：与地图宿主受同一套 AOSP 14 限制（`allowEmbedded` 或 `INTERNAL_SYSTEM_WINDOW`），触摸还需要 `INJECT_EVENTS`，并且会把原厂桌面的其他界面一起带进来。
- **把 `HardwareBuffer` 导入 Pixel Journey 当纹理在卡片内绘制**：跟随卡片移动、缩放和裁剪的效果最好，但框架目前没有外部纹理或嵌入视图的能力，需要改框架。
- **转发触摸让车模旋转**：原厂客户端会转发，但同一通道也会把点按交给场景脚本（原厂 APA 卡片由此触发泊车点击事件）。本实现只显示画面，不发送任何输入。
- **复制原厂模型、脚本或 `.so` 自行渲染**：违反"不复制原厂资源"，且 JNI 库脱离原应用无法工作。

## 实车验收步骤

车辆静止并挂 P 挡时执行，全部为只读命令。

```sh
adb shell pm path com.tinnove.renderserver
adb shell dumpsys package com.tinnove.renderserver | grep -E 'versionName|CocosRemoteRenderService|permission|protectionLevel'
adb logcat -s SrHost
```

1. 平板或未安装服务的环境：日志出现"没有 com.tinnove.renderserver，SR 不可用"和"状态 Missing"，面板显示该提示，`dumpsys activity services dev.deepal.desktop` 里不应出现对渲染服务的绑定。
2. 车机：启动后应依次看到"渲染服务 … 是系统应用，签名 SHA-256 …"、"状态 Connecting"和"状态 Live"，左屏车模位置出现原厂渲染画面，没有占位提示。签名摘要可与原厂桌面的证书对照（`桌面.apk` 的签名证书 SHA-256 为 `A0:D1:80:64:11:6A:14:F4:D9:E2:F5:0C:34:15:6E:98:3C:B2:71:51:86:A7:E7:84:76:E7:5D:84:7B:A5:75:EB`）；两者不同不一定有问题，只说明服务端用了另一把密钥。若看到"不是系统应用，按没有服务处理"，说明这台车机上该包不是系统自带，需要有依据后再放宽。若看到"系统不允许本应用绑定渲染服务"，说明服务没有对本应用开放（未导出，或要求平台签名才有的权限），普通安装用不了。
3. 拖动分隔条、切换 2:1、1:2、全屏和换位：拖动和动画期间画面收起，稳定后 220 毫秒淡入，位置与 `sr_frame` 一致；打开分屏菜单和控制弹层时画面必须隐藏。
4. 退到后台再回来、熄屏再点亮：画面恢复，不重复建立实例；`adb shell dumpsys activity services com.tinnove.renderserver` 中本应用的连接数应保持为一个。
5. 原厂车辆中心或其他使用渲染服务的应用同时打开时，它们的画面不应因本应用而变化。
