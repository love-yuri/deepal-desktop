# 深蓝 L06 车辆数据接入

## 数据路径

`android/kotlin/VehicleData.kt` 分别在两个工作线程上查询原厂 `virtualcar_service` 和 Android Car，每秒合并一次，优先使用原厂返回的有效值；超过 15 秒未更新的来源作废。非车机且未安装 `android.car` 时不轮询。JNI `VehicleData.publish` 以 `(IIIFFIIII)V` 传递里程、电量、行程时间、行程里程、能耗、挡位、灯光、温度和车速。

### 原厂车况只读通道

依据原厂 `桌面.apk` 的 `com.openos.virtualcar` AIDL 桩、`VirtualCarValue` Parcel 格式、`VirtualCarCabinManager`、`VirtualCarSensorManager` 和 `com.adayo.apacard.utils.DataFormatUtil`。通过系统允许访问的 `ServiceManager.getService` 请求 `IVirtualCar`，再请求 `IVirturalCarProperty`，只查询连接和属性。接口不可访问、被拒绝或者值不匹配时，不强行绕过限制。

| 项目 | 属性编号 | 解码假设（静态分析，不是车厂保证） |
| --- | --- | --- |
| 电量 | 826279295、826278488 | PCU_SOC_DSP 优先，动力电池剩余 SOC 备用，仅接受 0–100 |
| 续航 | 826279620、826278541 | 仪表纯电续航或剩余里程，排除无效值 2047 |
| 本次纯电行程 | 826279312、826279313、826279375 | 米、分钟、电耗偏移 200 后除 10；需核对信号单位、车型支持及重置规则 |
| 挡位和灯光 | 826278449、826278785 | 挡位枚举、灯光开关。C518 的灯光属性映射到 HEADLIGHTS_SWITCH，不能证明灯泡实际点亮 |
| 车速 | 828375554 | `SENSOR_TYPE_CAR_SPEED` 的 Float 值，按 km/h 取整，仅接受 0–400（静态分析，待实车核对） |
| 车外温度 | 945815826 区域 2 | C518 按原厂 TemperatureManagerImpl 检查 960498194 区域 4 等于 2、829437214 区域 0 第 72 字节的 0x0c 位清零，再取摄氏整数。其他车型保留 828375582 后备 |

### Android Car 后备通道

`getPropertyList` 只查询下表九项，缓存支持的属性。每 30 秒刷新，`CAR_ENERGY` 或 `CAR_SPEED` 授权状态变化后在下一次采样刷新。单项访问被拒时，本轮缓存期内跳过该属性，其他属性继续读取。连接或整轮采样失败时清空快照，等待 30 秒再重连。

## 属性清单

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
| 车速 | `PERF_VEHICLE_SPEED_DISPLAY`、`PERF_VEHICLE_SPEED` | 291504648、291504647 | 按 Android Car 定义以 m/s 乘以 3.6 取整为 km/h；优先显示车速，仅接受 0–400 | `CAR_SPEED`，运行时授权 |

电量为 `round(100 × 剩余 Wh / 容量 Wh)`，限制为 0–100%，不是厂商表显 SOC；分母无效不显示百分比。车速无有效读数时保持 -1，车辆卡片显示 `--` 和单位。未安装 `android.car`、属性状态非 `STATUS_AVAILABLE`、服务断开、没有权限或属性不支持时显示占位符、无高亮或未知状态。普通非负数值缺省 -1，电耗允许负值，缺省 -1000，挡位空串，温度 JNI 缺省 `Int.MIN_VALUE`，C++ 映射为 `std::nullopt`。

## 空调读写

C518 通过桌面.apk 的 `VirtualCarHvacManager` 和 `IVirturalCarProperty.getValue` 每秒独立读取。此路径不依赖 Android Car 控制授权。表中的区域是原厂虚拟车的区域，不能直接套用底层 VHAL 区域。

| 读数 | 属性 | 区域与取值 |
| --- | --- | --- |
| 主驾、副驾设定温度 | 895484165 | 区域 1、4，各自读取，17.5–32.5°C，半度步长 |
| 风量 | 893387017 | 区域 1，0–8 档 |
| 前挡、后窗除霜 | 859832579 | 区域 1、2，1 关、2 开 |
| A/C、电源 | 893387010、893387009 | 区域 1，1 关、2 开 |
| 循环 | 893387016 | 区域 1，1 内循环、2 外循环、3 自动 |

### C518 控制

`L06Climate.kt` 通过应用自身身份访问原厂属性服务。按 `IVirturalCarProperty` 的事务 9 查询配置，要求属性为 `READ_WRITE`、类型匹配、包含对应区域且当前值有效。配置每 30 秒刷新，点按时重新核对配置并换算目标值。JNI 分别传递读数、可操作位图和诊断；控制命令只传界面目标值。按钮可点表示车机配置允许尝试，普通签名应用的写权限仍待实车验证。

- 只在点按后通过事务 2 发送一次 `VirtualCarValue`，与原厂 `VirtualCarPropertyManager.setValue` 一致。温度用 Float，其余用 Integer。调节范围同时受上表和区域上下限约束。自动循环下首次点击切到内循环，之后在内外循环间切换。不会附带开启电源或切换双区同步。
- 点按后界面立即显示预测值，不显示“只读”或“等待回读”状态，也不阻塞在全屏面板操作。界面在 2 秒内核对轮询读回值：与目标一致即确认；超时则回退到车辆当前读数并弹出错误提示。发送失败也通过同一错误通道回退并提示原因。不重发或改走另一接口。
- 写入收到 `-203` 或安全异常后，本次桌面会话内该项只读，其他区域独立判断。无配置或缺少有效读数时禁用相应调节。可以通过座椅入口打开原厂空调。

驻车验收时，先对照原厂面板核实两区读数和同步状态。单击主驾温度加半度，确认界面立即变化、2 秒内车辆读回后保持目标值，再核对原厂面板并按需恢复。若受限，记录错误提示并确认界面回退且读数继续更新。其余项目逐项核对，注意前后风窗和内外循环的方向。JVM 回归见 `android/test/L06ClimateTest.kt`，仅模拟属性服务。

### Android Car 后备控制

`Climate.kt` 对没有原厂控制路径且未被拒绝的项目保留 Android Car 接口。仅在已有 `CONTROL_CAR_CLIMATE` 授权时查询标准 HVAC 属性。温度按 VHAL 的摄氏配置范围和步长调整，风量按该区域的最小最大档位校验，除霜严格区分前后风窗。只在用户操作、配置允许读写时写入一次，不在写入线程等待读回；界面按同样 2 秒读回核对确认或回退。大灯仍为只读。

## C518 顶栏

- 蜂窝制式和格数沿用原厂 SystemUI 的 MobileDataControllerImpl 和 MobileDataIcons。经 `com.incall.SVR_MNG_SERVICE` 的 ISvrManager 事务 6 获取 `com.incall.tbox.service`，再由 ITSManager 事务 62、63 每两秒读取 COPS、CSQ。制式索引 1–4 对应 2G、3G、4G、5G，格数 0–4。未读到时保留 Android 电话服务回调。蓝牙音频同时检查输入和输出设备。
- 原厂桌面 SDK 的 EVS 消息 1010 对应循环录制查询，21008 是状态变更。实车普通安装包没有 EVS 直接查询授权，虚拟车 826279681 只对应录像开关，不能据此点亮红点。
- 记录仪状态依赖已授权的本机 ADB 助手。助手只匹配 `com.changan.evs.appservice` 当前进程的 EVS 诊断，取 DvrCycleRecordMonitor 每约 10 秒发布的 Current State，或 DvrManager 的状态变更和查询结果。三者都来自 `getCycleRecordState()`。不采集录像文件，不保存日志，不向桌面传递原文。只表示循环录制，无法单独识别紧急片段保存。
- 桌面每两秒读取一次三态值，样本满 15 秒失效。助手断开、日志格式不匹配或数据过期时显示“未知”。固件升级后需复核日志格式。前台结束后停止采样，无请求时助手关闭日志流。

2026-12-20 在 C518 驻车时验证了两区 24.5°C、0 档、五项开关、P 挡、车外 6°C、5G、录像中，以及切回桌面后恢复录像状态。未操作空调或切换录制。行程三项当时返回 -211，继续显示不可用。解码回归见 `android/test/L06SignalsTest.kt`。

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

以下是从原厂及第三方代码中找到的线索，未在 L06 上验证，也未用于运行时采样。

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
| 转向灯、雾灯 | `TURN_SIGNAL_STATE` `0x11400408` 等 | 枚举 | `CAR_EXTERIOR_LIGHTS` | 特权权限 |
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

`dumpsys` 需要 shell 权限，所以只用于人工核对，应用本身不读取。

## 依据

- 属性编号与读权限：AOSP `packages/services/Car` 的 `car-lib/api/current.txt`（`android-14.0.0_r1`）。可在本机 SDK 的 `platforms\android-34\optional\android.car.jar` 上用 `javap -constants` 复核。
- 单位与语义：`hardware/interfaces` 的 `automotive/vehicle/aidl_property/android/hardware/automotive/vehicle/VehicleProperty.aidl`，同一版本。
- 保护级别：`packages/services/Car` 的 `service/AndroidManifest.xml`，同一版本。
- 车机环境：`C:\love-yuri\deepal\vulkan.md`，型号 C518，MediaTek MT8678，Android 14 / API 34。
- 原厂桌面：`C:\love-yuri\deepal\桌面-反编译信息.md`、`C:\love-yuri\deepal\apks\_analysis\manifest.xml`。
- deepal-toolbox：`C:\love-yuri\deepal\deepal-toolbox\android\app\src\main\java\dev\deepal\toolbox\ambient\C518AmbientClient.kt`。
