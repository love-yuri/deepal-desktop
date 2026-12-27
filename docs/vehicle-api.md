# 深蓝 L06 车辆数据接入

## 数据路径

`android/kotlin/vehicle/VehicleService.kt` 汇总车辆状态，经 `android/kotlin/Native.kt` 的 `publishInt / publishFloat` 按字段上报；C++ 侧由 `src/app/native_bridge.cppm` 统一写入 `VehicleStateService`（`src/vehicle_control/vehicle_state.cppm`）的对应属性，界面逐项绑定，不影响其它字段。

C518 车况只有一个 1 秒定时任务，空调没有定时任务。

- 连接原厂聚合服务后由事件推送更新自充电起里程与平均电耗；1 秒任务同时读取车外温度及其两个有效性标记，并只做聚合服务连接看门狗（未连接或断线时重试）。首次立即执行，上一轮仍在排队或执行时跳过本次。读数无效或服务不可用时只清空对应字段。
- 原厂虚拟车服务通过 `IVirturalCarProperty.register`（事务 5）订阅表显电量、表显续航、选挡、大灯和空调，停止时通过事务 6 注销。批量回调（事务 2）和单项回调（事务 3）都先读取每个对象的存在标记，解析属性编号、区域、状态和值。按回调内容直接更新，不重读属性。错误回调（事务 4）将对应属性标为不可用。
- Android Car 订阅仪表车速、仪表 WarningIcon（转向灯与 ACC/IACC/NCA 指示灯）、实际挡位、智驾与巡航属性。服务就绪或权限申请返回时补订缺失属性，按支持清单及已知权限过滤，不主动读值探测。
- 回调项在首个有效事件前保持未知。正常静默时保留最后一次有效值，出错或服务断开时清空相关读数。无定时补读、无第二数据源切换。蜂窝和记录仪仍每 2 秒采样，见下方顶栏说明。

### 原厂车况只读通道

依据原厂 `桌面.apk` 的 `com.openos.virtualcar` AIDL 桩、`VirtualCarValue` Parcel 格式、`VirtualCarCabinManager`、`VirtualCarSensorManager` 和 `com.adayo.apacard.utils.DataFormatUtil`。通过系统允许访问的 `ServiceManager.getService` 请求 `IVirtualCar`，再请求 `IVirturalCarProperty`，只查询连接和属性。接口不可访问、被拒绝或者值不匹配时，不强行绕过限制。

| 项目 | 属性编号 | 解码假设（静态分析，不是车厂保证） |
| --- | --- | --- |
| 电量 | 826279295 | PCU_SOC_DSP 回调，仅接受 0–100 |
| 续航 | 826279620 | 仪表纯电续航回调，排除无效值 2047 |
| 挡位和灯光 | 826278449、826278785 | 挡位枚举、灯光开关。C518 的灯光属性映射到 HEADLIGHTS_SWITCH，不能证明灯泡实际点亮 |
| 车外温度 | 945815826 区域 2 | C518 按原厂 TemperatureManagerImpl 检查 960498194 区域 4 等于 2、829437214 区域 0 第 72 字节的 0x0c 位清零，再取摄氏整数。 |

2026-12-20 驻车时本次纯电行程三项（826279312/826279313/826279375）返回 `-211 INVALID_RESULT`，已不再使用；左屏改为原厂底部“补能后行驶”卡片同源的自充电起数据，见下节。

### 自充电起里程与平均电耗（与桌面底部卡片同源）

原厂 `桌面.apk` 的 `com.adayo.apacard.data.Presenter` 和 `SubViewCharge` 通过 `com.tinnove.polymericservice.IPolymericService` 注册事件监听（能力码 1108，事件号 6001），以 `requestRegisterPostAliasList`（方法 1039，能力码 1108）登记 `vc_alias_reev_recharge_energy_elec_driving_distance` 与 `vc_alias_reev_recharge_energy_elec_average_power`，再用 `getUniversalValue`（能力码 1101，方法 1044）刷新初值，后续数值由 `IPolymericEventListener.onEvent` 的数据 Map（`result_params_alias` / `result_params_value`）推送。`android/kotlin/vehicle/Polymeric.kt` 按相同的服务名 `polymeric_service`、接口描述符、`WTRequestModel` / `WTResultModel` Parcel 布局、能力码、事件号和方法号只读接入：连接成功后注册事件监听、登记别名并同步读一次初值，之后全程由事件回调更新，不逐秒读取，也不写车辆信号。

- 里程原值为整数米，按原厂 `DataFormatUtil.formatDistance` 截断到 0.1 km（`metres / 100 / 10f`）；负数或非数值无效。
- 平均电耗原值为 0–510 的整数，按原厂 `formatEvElecCost` 偏移 200 后除 10，得到 kWh/100km，允许负值；超出范围或非数值无效。
- 服务不存在、调用失败、返回非 `000000` 结果或别名无值时，对应字段清空，左屏显示 `--`；下次采样按 5 秒退避重试。普通安装包调用该服务和别名是否受车机鉴权限制，待实车验证。

### 转向灯与智驾状态（与 SystemUI 仪表图标同源）

通过同一个 Android Car `CarPropertyManager` 监听器订阅 `ID_IP_CLUSTER_WARN_ICON_INFO`（692073946，厂商属性，按区域回调整数状态码），解码规则取自 SystemUI `ClusterWarnIconInfo`、`ParkingBrakeWarnInfo` 和 `IDASInfo`：

| 区域 | 含义 | 顶栏显示 |
| ---: | --- | --- |
| 30、31 | 左、右转向灯 | 状态码 1 点亮对应箭头；状态码随闪烁在 0/1 跳变，回到 0 后箭头保留 380 ms 再隐藏（与 SystemUI `WarnLightUtils` 一致）；其他值或空值未知，立即隐藏 |
| 64、65 | ACC、IACC 指示灯 | 低 4 位 1/2 表示显示/闪烁；状态码颜色段 `0x20` 为绿色激活、`0x30` 为琥珀提醒，其他颜色段不点亮顶栏 |
| 68 | NCA 指示灯 | 低 4 位 1/2 表示显示/闪烁；颜色段 `0x10` 为绿色激活，其余不点亮顶栏 |

智驾状态按 NCA > IACC > ACC 取最高优先级激活项：绿色显示 `NCA`/`IACC`/`ACC` 与对应胶囊底，琥珀显示提醒色；无激活或提醒信号时隐藏整个智驾胶囊，包括尚未收到回调的情况。顶栏大灯后的车辆状态指示按转向灯、智驾的优先级依次水平排列，哪项点亮就显示哪项，不点亮的不占位，后续新增的指示继续往后追加。该属性与 `ID_IP_CLUSTER_SPEED` 同属厂商属性，读取权限、各区域初始回调和颜色语义仍待实车用 `adb logcat -s CarProperties:I VehicleService:I` 核对；若订阅被拒绝，顶栏隐藏对应的转向灯和智驾指示，不影响其它车况。

### 原厂仪表车速（与 SystemUI ClusterView 同源）

通过反射调用车机运行库的 `CarPropertyManager.registerListener(..., 0.0f)` 订阅 `ID_IP_CLUSTER_SPEED`（557855977，原始值 0.01 km/h）。有效车速按 `(int)(raw × 0.01f)` 截断取整，上限 360，整数车速变化时立即发布。监听有效期间，车速不变时保留最近一次事件值。首个有效事件到达前、原始值无效（如 `65535`）、订阅失败、属性不可用、回调报错或服务断开时显示 `--`。不主动读取车速，也不切换到其他车速来源。

驻车时可运行 `adb logcat -s VehicleService:I DriveAssist:I` 并启动桌面。`已订阅 IP_CLUSTER_SPEED` 仅表示注册成功。首次收到有效事件或从不可用状态恢复时会记录 `IP_CLUSTER_SPEED onChangeEvent raw=… speed=… km/h`，该行可用于确认回调确实返回了数据。后续连续有效事件不逐条打印。

### 智驾与巡航属性（待实车验证）

下列九个属性为厂商 ID，不在 SDK 34 的 `android.car.jar` 具名常量中，值类型和枚举含义均未验证。代码只把它们记录为原值：`DriveAssist` 标签在值变化时写 `名称 id=… 原值 类型:值`，值是整数时原样上报到 `DriveAssistService`，界面在含义确认前不绑定。

| 名称 | ID | 说明 |
| --- | ---: | --- |
| `ACC_WORK_MODE` | 557847335 | 待实车验证 |
| `IACC_WORK_MODE` | 557855744 | 待实车验证 |
| `ACC_IACCHWA_MODE` | 557855748 | 待实车验证 |
| `ADS_STATUS_INFO` | 692073541 | 待实车验证 |
| `DRIVE_ASSIST_STATUS_FEEDBACK` | 692073702 | 待实车验证 |
| `CRUISE_INDICATE` | 692074147 | 待实车验证 |
| `TAR_CRUISE_SPD` | 557856418 | 待实车验证 |
| `ADS_AUTODRIVESTATE` | 826278877 | 待实车验证 |
| `ADS_NDA_STATUS` | 826279499 | 待实车验证 |

`CURRENT_GEAR`（289408001）只记录原值到日志与 `VehicleStateService::current_gear`，不参与挡位显示；C518 选挡只取原厂虚拟车回调。

### 其他车型的 Android Car 标准属性

其他搭载 Android Car 的车型通过下列属性回调读取车况，C518 不重复订阅这些属性。

属性名和十进制编号取自本机 Android SDK 34 的 `optional/android.car.jar`，以 `javap -constants android.car.VehiclePropertyIds` 核对。**这些是 Android 标准接口，不是已在 L06 验证的厂商 ID**。使用全局区域 0。权限列列出应用申请或尝试的 `android.car.permission.*`，实际授权由车机决定。

| UI | `VehiclePropertyIds` | ID | 解码 | 权限或限制 |
| --- | --- | ---: | --- | --- |
| 续航 | `RANGE_REMAINING` | 291504904 | 米除以 1000 后取整；标准定义为综合续航，不保证与表显纯电续航一致 | `CAR_ENERGY` |
| 剩余电量 | `EV_BATTERY_LEVEL` | 291504905 | Wh，作为电量百分比的分子 | `CAR_ENERGY` |
| 当前电池容量 | `EV_CURRENT_BATTERY_CAPACITY` | 291504909 | Wh，优先作为分母 | `CAR_ENERGY`，需平台支持 |
| 标称电池容量 | `INFO_EV_BATTERY_CAPACITY` | 291504390 | Wh，当前容量不可用时回退 | `CAR_INFO`，AOSP 14 为 normal |
| 选挡 | `GEAR_SELECTION` | 289408000 | `VehicleGear` 的 4/2/1/8 对应 P/R/N/D | `CAR_POWERTRAIN` |
| 大灯 | `HEADLIGHTS_STATE` | 289410560 | 0 关闭、1/2 点亮、其他未知 | 尝试 `CAR_EXTERIOR_LIGHTS`，依赖车厂授权 |
| 车外温度 | `ENV_OUTSIDE_TEMPERATURE` | 291505923 | 摄氏度，保留负温度，取整 | `CAR_EXTERIOR_ENVIRONMENT` |

电量为 `round(100 × 剩余 Wh / 容量 Wh)`，限制为 0–100%，不是厂商表显 SOC；分母无效不显示百分比。车速无有效读数时保持 -1，车辆卡片显示 `--` 和单位。未安装 `android.car`、属性状态非 `STATUS_AVAILABLE`、服务断开、没有权限或属性不支持时显示占位符、无高亮或未知状态。普通非负数值缺省 -1，电耗允许负值，缺省 -1000，挡位空串，温度 JNI 缺省 `Int.MIN_VALUE`，C++ 映射为 `std::nullopt`。

## 空调读写

C518 通过桌面.apk 的 `VirtualCarHvacManager` 和 `IVirturalCarProperty` 读取，`hvac/HvacService.kt` 对八项属性按区域处理变化回调，包括主副驾设定温度；此路径不依赖 Android Car 控制授权。表中的区域是原厂虚拟车的区域，不能直接套用底层 VHAL 区域。

| 读数 | 属性 | 区域与取值 |
| --- | --- | --- |
| 主驾、副驾设定温度 | 895484165 | 区域 1、4，各自读取，17.5–32.5°C，半度步长 |
| 风量 | 893387017 | 区域 1，0–8 档 |
| 前挡、后窗除霜 | 859832579 | 区域 1、2，1 关、2 开 |
| A/C、电源 | 893387010、893387009 | 区域 1，1 关、2 开 |
| 循环 | 893387016 | 区域 1，1 内循环、2 外循环、3 自动 |

### C518 控制

`android/kotlin/hvac/L06Climate.kt`（包 `dev.deepal.desktop.hvac`）通过应用自身身份访问原厂属性服务。按 `IVirturalCarProperty` 的事务 9 查询配置，要求属性为 `READ_WRITE`、类型匹配、包含对应区域且当前值有效。配置缓存 30 秒，到期后在下次回调时按需刷新，点按时重新核对配置并换算目标值。JNI 分别传递读数、可操作位图和诊断；控制命令只传界面目标值。按钮可点表示车机配置允许尝试，普通签名应用的写权限仍待实车验证。

- 只在点按后通过事务 2 发送一次 `VirtualCarValue`，与原厂 `VirtualCarPropertyManager.setValue` 一致。控制命令与回调处理都在 `deepal-vehicle` 线程串行执行；一轮读回通过 `Native.publishInts` 作为一条消息上报，界面不会看到半新半旧的组合。温度用 Float，其余用 Integer。调节范围同时受上表和区域上下限约束。自动循环下首次点击切到内循环，之后在内外循环间切换。不会附带开启电源或切换双区同步。
- 点按后界面立即显示预测值，不显示“只读”或“等待回读”状态，也不阻塞在全屏面板操作。界面在 2 秒内核对回调值：与目标一致即确认；超时则回退到最后一次车辆回报值并弹出错误提示。发送失败也通过同一错误通道回退并提示原因。不重发或改走另一接口。
- 写入收到 `-203` 或安全异常后，本次桌面会话内该项只读，其他区域独立判断。无配置或缺少有效读数时禁用相应调节。可以通过座椅入口打开原厂空调。

驻车验收时，先对照原厂面板核实两区读数和同步状态。单击主驾温度加半度，确认界面立即变化、2 秒内车辆读回后保持目标值，再核对原厂面板并按需恢复。若受限，记录错误提示并确认界面回退且读数继续更新。其余项目逐项核对，注意前后风窗和内外循环的方向。JVM 回归见 `android/test/L06ClimateTest.kt`，仅模拟属性服务。

### 其他车型的 Android Car 控制

`hvac/HvacService.kt` 在其他车型通过 `CarProperties` 接收 Android Car 空调回调，按属性和分区直接更新。仅在已有 `CONTROL_CAR_CLIMATE` 授权时查询标准 HVAC 属性。温度按 VHAL 的摄氏配置范围和步长调整，风量按该区域的最小最大档位校验，除霜严格区分前后风窗。只在用户操作、配置允许读写时写入一次，不在写入线程等待读回；界面按同样 2 秒读回核对确认或回退。大灯仍为只读。

## C518 顶栏

- 蜂窝制式和格数沿用原厂 SystemUI 的 MobileDataControllerImpl 和 MobileDataIcons。经 `com.incall.SVR_MNG_SERVICE` 的 ISvrManager 事务 6 获取 `com.incall.tbox.service`，再由 ITSManager 事务 62、63 每两秒读取 COPS、CSQ。制式索引 1–4 对应 2G、3G、4G、5G，格数 0–4。未读到时保留 Android 电话服务回调。蓝牙音频同时检查输入和输出设备。
- 原厂桌面 SDK 的 EVS 消息 1010 对应循环录制查询，21008 是状态变更。实车普通安装包没有 EVS 直接查询授权，虚拟车 826279681 只对应录像开关，不能据此点亮红点。
- 记录仪状态依赖已授权的本机 ADB 助手。助手只匹配 `com.changan.evs.appservice` 当前进程的 EVS 诊断，取 DvrCycleRecordMonitor 每约 10 秒发布的 Current State，或 DvrManager 的状态变更和查询结果。三者都来自 `getCycleRecordState()`。不采集录像文件，不保存日志，不向桌面传递原文。只表示循环录制，无法单独识别紧急片段保存。
- 桌面每两秒读取一次三态值，样本满 15 秒失效。助手断开、日志格式不匹配或数据过期时显示“未知”。固件升级后需复核日志格式。前台结束后停止采样，无请求时助手关闭日志流。

2026-12-20 在 C518 驻车时验证了两区 24.5°C、0 档、五项开关、P 挡、车外 6°C、5G、录像中，以及切回桌面后恢复录像状态。未操作空调或切换录制。行程三项当时返回 -211，已改用原厂聚合服务的自充电起数据；`PolymericClient` 和 `ID_IP_CLUSTER_WARN_ICON_INFO` 为 2026-12-24 新增，尚未实车核对。解码回归见 `android/test/L06SignalsTest.kt`。

## 驻车核对

先确认车机有 `android.car` 和相应权限，再对比原厂表显。分别记录充电状态、当前续航、车外温度以及驻车挡。由驾驶员使用原厂开关改变灯光并观察本桌面，只读核对。拒绝权限后应仍能启动，不能出现 Windows 示例数值。需要厂商资料时记录实际支持的属性和区域，勿根据反编译中的混淆类名猜测参数。

## 权限与保护级别

下表取自 AOSP `android-14.0.0_r1` 的车服务清单 `service/AndroidManifest.xml` 和 `car-lib/api/current.txt` 里的 `@RequiresPermission` 注解，与车机的 Android 14 / API 34 对应。厂商可以改写保护级别，实车以车机上的 `pm list permissions -f` 为准。`signature|privileged` 权限只有平台签名或列入白名单的特权应用才能获得，`pm grant` 无法授予。权限名均省略前缀 `android.car.permission.`。

| 权限 | 保护级别 | 读取时受保护的属性 | 普通签名应用 |
| --- | --- | --- | --- |
| `CAR_INFO` | normal | `INFO_EV_BATTERY_CAPACITY`、`INFO_MODEL`、`INFO_MODEL_YEAR` | 声明即得 |
| `CAR_POWERTRAIN` | normal | `GEAR_SELECTION`、`CURRENT_GEAR`、`IGNITION_STATE`、`PARKING_BRAKE_ON` | 声明即得 |
| `CAR_EXTERIOR_ENVIRONMENT` | normal | `ENV_OUTSIDE_TEMPERATURE` | 声明即得 |
| `CAR_ENERGY_PORTS` | normal | `EV_CHARGE_PORT_CONNECTED`、`EV_CHARGE_PORT_OPEN` | 声明即得 |
| `CAR_ENERGY` | dangerous | `EV_BATTERY_LEVEL`、`EV_CURRENT_BATTERY_CAPACITY`、`RANGE_REMAINING`、`EV_CHARGE_STATE`、`EV_CHARGE_TIME_REMAINING` | 需运行时授权 |
| `CAR_SPEED` | dangerous | `PERF_VEHICLE_SPEED`、`PERF_VEHICLE_SPEED_DISPLAY` | 需运行时授权 |
| `CAR_EXTERIOR_LIGHTS` | signature\|privileged | `HEADLIGHTS_STATE`、`HIGH_BEAM_LIGHTS_STATE`、`TURN_SIGNAL_STATE`、`HAZARD_LIGHTS_STATE` | 通常不可得 |
| `CONTROL_CAR_EXTERIOR_LIGHTS` | signature\|privileged | `HEADLIGHTS_SWITCH`、`HIGH_BEAM_LIGHTS_SWITCH` | 通常不可得 |
| `CONTROL_CAR_DOORS` | signature\|privileged | `DOOR_LOCK`、`DOOR_POS`、`DOOR_MOVE` | 通常不可得 |
| `CAR_MILEAGE` | signature\|privileged | `PERF_ODOMETER` | 通常不可得 |
| `CAR_TIRES` | signature\|privileged | `TIRE_PRESSURE` | 通常不可得 |
| `CONTROL_CAR_CLIMATE` | signature\|privileged | `HVAC_TEMPERATURE_CURRENT`、`HVAC_TEMPERATURE_SET`、`HVAC_FAN_SPEED` | 通常不可得 |

本应用运行时只请求 `CAR_ENERGY` 与 `CAR_SPEED`。权限表包含调研项，不代表应用已申请全部权限。即使权限已授予，车机服务和相应属性也可能不存在。普通签名安装时大灯可能显示未知。

## 调查过的其它数据路径

原厂桌面底部“补能后行驶”卡片通过 `com.tinnove.polymericservice.IPolymericService` 读取通用信号；本桌面已用同源服务和别名只读接入自充电起里程/电耗（见上节），但普通应用的鉴权仍待实车核对。以下是从原厂及第三方代码中找到的线索，未在 L06 上验证，也未用于运行时采样。

| 路径 | 出处 | 不采用的原因 |
| --- | --- | --- |
| `libNidSOA.so` 与 `com.changan.service.*` JNI（SOA/DDS） | `C:\love-yuri\deepal\桌面-反编译信息.md` 第 7.4 节，原厂桌面清单 | 原厂私有库，未确认第三方部署条件与授权。 |
| 原厂桌面的 `Settings.Global` 与广播 | `C:\love-yuri\deepal\桌面-反编译信息.md` 第 6 节 | 只有桌面显隐、全屏等开关，没有车辆数据。 |

原厂桌面清单声明了 `CONTROL_CAR_APP_LAUNCH` 和 `CAR_CONTROL_AUDIO_VOLUME`，但仅凭声明不能确认目标固件的 Android Car 服务可用、VHAL 支持哪些属性或第三方能获得哪些权限。

## 未接入的官方属性

| 数据 | 属性 | 单位 | 权限 | 未接入原因 |
| --- | --- | --- | --- | --- |
| 总里程 | `PERF_ODOMETER` `0x11600204` | km | `CAR_MILEAGE` | 特权权限，且不能代替单次行程 |
| 充电状态、剩余充电时间 | `EV_CHARGE_STATE` `0x11400f41`、`EV_CHARGE_TIME_REMAINING` `0x11400f43` | 枚举、秒 | `CAR_ENERGY` | 普通应用可读，数据结构里没有对应字段 |
| 充电枪连接、充电口盖 | `EV_CHARGE_PORT_CONNECTED` `0x1120030b`、`EV_CHARGE_PORT_OPEN` `0x1120030a` | 布尔 | `CAR_ENERGY_PORTS` | 普通应用可读；按用户说明 L06 没有充电口开关，数据结构里没有对应字段 |
| 电子手刹 | `PARKING_BRAKE_ON` `0x11200402` | 布尔 | `CAR_POWERTRAIN` | 普通应用可读，界面没有对应元素 |
| 转向灯、雾灯 | `TURN_SIGNAL_STATE` `0x11400408` 等 | 枚举 | `CAR_EXTERIOR_LIGHTS` | 特权权限；C518 顶栏改从仪表 WarningIcon 属性读取左右转向灯 |
| 车门开闭、后备箱 | `DOOR_POS` `0x16400b00` | 整数 | `CONTROL_CAR_DOORS` | 特权权限 |
| 胎压 | `TIRE_PRESSURE` `0x17600309` | kPa | `CAR_TIRES` | 特权权限 |
| 车型、年款 | `INFO_MODEL`、`INFO_MODEL_YEAR` | 字符串、整数 | `CAR_INFO` | 普通应用可读，界面没有用到 |

## 实车核对用的只读命令

以下命令都没有在本任务中执行，供验收时在已授权的 ADB shell 中查看车机实际情况。它们只读取信息，不写入任何属性。

```sh
# 各项车况权限在车机上的保护级别
pm list permissions -f | grep -A4 "android.car.permission"
# 本应用实际拿到的权限
dumpsys package dev.deepal.desktop | grep "car.permission"
# VHAL 当前上报的续航、电量、容量、挡位、门锁、大灯、温度、车速
dumpsys car_service --hal | grep -Ei "Property:(0x11600308|0x11600309|0x1160030d|0x11600106|0x11400400|0x11400401|0x16200b02|0x11400e00|0x11400e01|0x11600703|0x11600207)"
```

`dumpsys` 需要 shell 权限，所以只用于人工核对，应用本身不读取。2026-12-24 新增的仪表 WarningIcon 与聚合服务可另用 `adb logcat -s CarProperties:I VehicleService:I PolymericClient:W` 只读观察订阅、原值与失败原因。

## 依据

- 属性编号与读权限：AOSP `packages/services/Car` 的 `car-lib/api/current.txt`（`android-14.0.0_r1`）。可在本机 SDK 的 `platforms\android-34\optional\android.car.jar` 上用 `javap -constants` 复核。
- 单位与语义：`hardware/interfaces` 的 `automotive/vehicle/aidl_property/android/hardware/automotive/vehicle/VehicleProperty.aidl`，同一版本。
- 保护级别：`packages/services/Car` 的 `service/AndroidManifest.xml`，同一版本。
- 车机环境：`C:\love-yuri\deepal\vulkan.md`，型号 C518，MediaTek MT8678，Android 14 / API 34。
- 原厂桌面：`C:\love-yuri\deepal\桌面-反编译信息.md`、`C:\love-yuri\deepal\apks\_analysis\manifest.xml`。
- deepal-toolbox：`C:\love-yuri\deepal\deepal-toolbox\android\app\src\main\java\dev\deepal\toolbox\ambient\C518AmbientClient.kt`。
