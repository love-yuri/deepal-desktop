# 深蓝 L06 车辆 API

按桌面实际订阅的服务分组，默认车型为 C518。表中 `ID / 区域` 为十进制，`raw` 为原始读数，字节下标从 0 开始。未授权、未收到有效值或连接中断时，对应数据不可用。按变化推送的信号在正常静默期间保留上次读数。

## Android Car · 仪表、制动与电池

[VehicleService.kt](../android/kotlin/vehicle/VehicleService.kt) 通过 [CarPropertyManager](../android/kotlin/vehicle/CarProperties.kt) 共用一个监听器，按 `SENSOR_RATE_ONCHANGE` 订阅。属性表见 [VehicleIds.kt](../android/kotlin/vehicle/VehicleIds.kt)。

| 数据 | 属性 ID / 区域 | 取值与计算 |
| --- | --- | --- |
| 仪表车速 | `IP_CLUSTER_SPEED` 557855977 | `min(360, trunc(raw × 0.01))` km/h。仅接受整数 0–65534，65535 无效。例如 5678 显示 56 km/h |
| 自动驻车（Auto Hold） | `IP_CLUSTER_WARN_ICON_INFO` 692073946 / 20 | 33、34 为绿灯常亮、闪烁，表示正在驻车。32 为绿灯熄灭，17、18 为白灯待命。16 只表示白灯熄灭，保留上次驻车读数。其余值不可用 |
| 左、右转向灯 | `IP_CLUSTER_WARN_ICON_INFO` 692073946 / 30、31 | 1 亮，0 灭。SR 车模直接跟随仪表每次亮灭。顶栏单侧显示绿色箭头，双侧同时亮时显示一个闪烁的黄色三角灯 |
| 远光灯 | 692073946 / 35 | 0 熄灭，1 常亮、2 闪烁均显示蓝色平光束。区域 58 的自动远光指示不参与判定 |
| 主驾、副驾未系安全带 | 692073946 / 9、10 | 主驾 16 熄灭、17 常亮、18 闪烁。副驾 0 熄灭、1 常亮、2 闪烁。常亮和闪烁都显示告警 |
| 后排未系安全带 | 692073946 / 8 | 高四位 1、2、3 分别代表左、中、右座，低四位 0 熄灭、1 常亮、2 闪烁。每次只更新一个座位 |
| 充电中、外放电中 | 692073946 / 42、43 | 0 熄灭、1 常亮、2 闪烁。区域 41 仅表示充电枪连接，不用于判定充电 |
| 限速显隐 | 692073946 / 60 | 普通 1/2、电子眼 33/34 显示。取消 17/18、不确定 49/50 优先隐藏。0、16、32、48 分别关闭对应图标 |
| ACC、IACC | 692073946 / 64、65 | 低 4 位为 1 或 2 时，`raw & 0x70` 为 `0x20` 表示激活，`0x30` 表示提醒 |
| NCA | 692073946 / 68 | 低 4 位为 1 或 2 且 `(raw & 0x30) == 0x10` 时激活。显示优先级 NCA > IACC > ACC |
| 道路限速 | `IVS_INFO_CHANNEL` 561002237，子类型 0 | `byte[4] × 5` km/h，范围 1–400。报文 `00 00 00 01 06` 表示 30 km/h |
| 巡航设定速度 | 561002237，子类型 1 | `byte[4] × 256 + byte[5]` km/h，范围 1–254。仅在 ACC、IACC 或 NCA 激活时显示 |
| 制动开关、行车制动 | `DRV_FUNCTION_INFO` 692073669 / 6、`DRIVE_COMMON_CTRL` 692073677 / 2 | 前者为 1 或后者为 1、101 时点亮制动灯。否则任一为 0 判定为灭，其余未知 |
| BMS 剩余能量 | `BMS_RESIDUAL_ENERGY` 557856394 / 0 | `raw × 0.1` kWh，原值 1–1022 |
| BMS 电量比例 | `BMS_SOC_INFO` 557856446 / 0 | `raw × 0.001`，原值 1–1000，仅用于估算电池容量 |
| 实际挡位 | `CURRENT_GEAR` 289408001 | 保留原值。顶栏选挡取下方虚拟车服务 |

- [车速显示](../src/views/sr_framing.cppm)仅在 P 挡且上次显示为 0 时忽略 1–3 km/h 的抖动，不改动车速原值。
- [顶栏](../src/views/status_bar.cppm)为左右回调留出 40 ms 配对时间。转向灯灭时图形立即消失，灯位保留 550 ms，避免后面的提示反复移动。双闪跟随仪表亮灭，双侧持续报亮时每 400 ms 切换一次亮灭。
- C518 外放电时仪表灯会周期性熄灭约 1 秒。[充放电提示](../src/vehicle_control/vehicle_state.cppm)在熄灭 1.3 秒后撤下，切换方向或信号失效时立即更新。两灯同时亮时方向未知。
- 近光、远光独立显示，关闭或缺少读数时隐藏。Auto Hold 常驻灰色轮廓，仪表确认自动驻车时显示绿色实心图标。挡位、车速和制动开关不参与判定。
- 顶栏用一枚红色安全带图标提示任一座位未系安全带，蓝色插头表示外放电中。两项均只显示图标，充电时仍显示闪电和“充电中”。
- 点顶栏铃铛查看告警座位、充放电、近光灯、远光灯和自动驻车状态。五个座位的告警都明确关闭才显示“无告警”，充放电两灯都明确关闭才显示“未充放电”。没有有效提醒且读数不全时显示“不可用”。
- [IVS 解码](../android/kotlin/vehicle/L06Signals.kt)按无符号字节读取，子类型为 `byte[0] × 256 + byte[1]`。限速和巡航独立更新，短包及子类型 4 等其他事件不覆盖读数。区域 60 未上报时沿用 IVS 限速。

同一监听器还订阅以下智驾原值。枚举含义待核实，界面的激活状态和巡航值取上表信号。

| 属性 | ID |
| --- | --- |
| `ACC_WORK_MODE` | 557847335 |
| `IACC_WORK_MODE` | 557855744 |
| `ACC_IACCHWA_MODE` | 557855748 |
| `ADS_STATUS_INFO` | 692073541 |
| `DRIVE_ASSIST_STATUS_FEEDBACK` | 692073702 |
| `CRUISE_INDICATE` | 692074147 |
| `TAR_CRUISE_SPD` | 557856418 |
| `ADS_AUTODRIVESTATE` | 826278877 |
| `ADS_NDA_STATUS` | 826279499 |

## 虚拟车服务 · 表显车况与空调

[VirtualCar.kt](../android/kotlin/vehicle/VirtualCar.kt) 经 `virtualcar_service` 获取 `virtualcar_property_service`（`IVirturalCarProperty`）。车况和空调分别注册回调。属性接口事务号为注册 5、注销 6、读取 3、配置 9、写入 2。只有车外温度及其校验项每秒读取一次。

| 数据 | ID / 区域 | 取值与计算 |
| --- | --- | --- |
| 表显电量 SOC | 826279295 / 0 | 0–100，四舍五入为整数百分比 |
| 纯电续航 | 826279620 / 0 | `0 ≤ raw < 2047`，截断为整数 km |
| 选挡 | 826278449 / 0 | 4 = P，2 = R，1 = N，8 = D |
| 近光灯 | 826278785 / 0 | 2 或 true 开，显示绿色斜光束。1 或 false 关 |
| 车外温度 | 945815826 / 2 | −40 至 87 °C，截断取整。须同时满足 960498194 / 4 等于 2、829437214 / 0 的 `(byte[71] & 0x0C) == 0` |
| 主驾、副驾设定温度 | 895484165 / 1、4 | 17.5–32.5 °C，步长 0.5 °C。界面值为摄氏度 × 2，写回时除以 2 |
| 风量 | 893387017 / 1 | 整数 0–8 档 |
| 前、后除霜 | 859832579 / 1、2 | 1 关，2 开 |
| A/C、空调电源 | 893387010 / 1、893387009 / 1 | 1 关，2 开 |
| 空气循环 | 893387016 / 1 | 1 内循环，2 外循环，3 自动。仅写入内、外循环 |

[空调](../android/kotlin/hvac/L06Hvac.kt)仅在读数有效且分区配置允许时写一次。2 秒内未收到目标值则回退。遇到 `-203` 或权限异常，该项在本次会话内只读。座椅加热、通风由原厂空调页处理。

## 聚合服务 · 自充电起的行程

[Polymeric.kt](../android/kotlin/vehicle/Polymeric.kt) 监听 `polymeric_service` 的能力 1108、事件 6001。通过能力 1101 的方法 1039 登记别名、1044 读取初值。后续按事件的 `result_params_alias` 和 `result_params_value` 更新，成功码为 `000000`。

| 数据 | 别名 | 取值与计算 |
| --- | --- | --- |
| 里程 | `vc_alias_reev_recharge_energy_elec_driving_distance` | 原值为非负整数米，`floor(raw / 100) / 10` km |
| 平均电耗 | `vc_alias_reev_recharge_energy_elec_average_power` | 原值 0–510，`(raw − 200) / 10` kWh/100 km，允许负值 |

### 预计到达电量

[ArrivalEnergy.kt](../android/kotlin/vehicle/ArrivalEnergy.kt) 计算每公里消耗的百分点，内置高德导航提供到当前终点或途经点的剩余里程。

1. 电池容量（kWh）= BMS 剩余能量 ÷ BMS 电量比例。
2. 每公里消耗的百分点 = 自充电起平均电耗 ÷ 电池容量。容量无效或电耗缺失、非正时，改用表显 SOC ÷ 纯电续航（km），两者须为正。
3. 预计电量（%）= `floor(表显 SOC − 剩余公里数 × 每公里消耗的百分点)`。结果为负提示纯电续航不足，缺少必要数据时显示不可用。

## DDS · SR 环境感知

[只读订阅](../src/services/sr_dds_reader.cppm)使用 `libddsc.so`，域 ID 为 5。[四个主题](../src/services/sr_data_source.cppm)共用前缀 `hmi_interface____HmiInterface__`，各路数据超过 1 秒未更新时失效。

| 主题后缀 | 数据 |
| --- | --- |
| `BasicObjfusion32` | 周边目标的 ID、类别、位置、朝向、长宽和制动状态 |
| `BasicMapRoadScene` | 车道线、护栏、路沿、墙、停止线、导向箭头等道路要素 |
| `BasicTrafficLightScene` | 主信号灯，1 红、2 黄、3 绿 |
| `BasicSmartDrivingTips` | 仅 C518 在仪表尚无读数时补显当前道路限速。状态为 1 且档位是 1–32 的整数时，限速为档位 × 5 km/h |

**C518 道路限速补显**

- [解码器](../src/services/sr_dds_decoder.cppm)只取 `smartdrivetips.speedlimit_fun` 字段 1（`las_tsrhostspdlimit`）和字段 5（`ads_spdlimitedstatus`）。档位范围沿用原厂同名信号的显示规则。巡航设定和下一路段限速不参与补显。
- [车辆卡片](../src/views/sr_view.cppm)优先使用仪表读数。仪表明确隐藏、解除或不确定时不补显。提示流超过 1 秒未更新、感知中断或场景不可用时撤下补显，保留有效的仪表限速。
- 2027-01-01 驻车实测，仪表红圈为 50 km/h，DDS 档位为 `10.0`、状态为 `1`。当时 IVS 只返回巡航设定，区域 60 返回 48。其他限速档位及解除状态仍待实车交叉验证。

`BasicObjfusion32` 的 `objx_type` 按原厂 `ObstacleType` 和 `tbsrobstaclecfg` 映射。周边目标的[固定尺寸表](../src/services/sr_frame.cppm)取自 C518 原厂导航 2075.612.8.jz 的 `SceneRebuild/Obstacle/Prefab`。按预制体根节点下可见网格的包围盒量取，含车灯和后视镜，排除倒影和地面阴影，取到毫米。桌面在加载时将各档自有网格居中、贴地并匹配固定外廓，阴影、遮挡和可见性也使用该外廓。

| 报文类型 | 原厂模型 | 长 × 宽 × 高（米） |
|---|---|---|
| 1 轿车 | Car | 4.798 × 2.208 × 1.552 |
| 28 微型车 | Minicar | 2.982 × 1.692 × 1.368 |
| 2 SUV | SUV | 4.628 × 2.103 × 1.592 |
| 29 面包车 | Van | 4.664 × 2.212 × 1.875 |
| 3、31 货车 | Truck | 7.993 × 2.374 × 2.824 |
| 33 大货车 | SuperLTruck | 12.957 × 2.607 × 3.270 |
| 4、42 巴士 | Bus | 10.399 × 3.046 × 3.061 |
| 32 大客车 | SuperLBus | 15.242 × 2.934 × 2.956 |
| 5 两轮车 | Two_Wheeler | 2.055 × 0.779 × 1.167 |
| 19 滑板车 | Scooter | 0.951 × 0.475 × 1.059 |
| 27 骑行者 | MotorCycleWithDriver | 2.055 × 0.779 × 1.799 |
| 7 行人 | Pedestrian | 0.831 × 0.484 × 1.734 |
| 10 锥桶 | ConeBucket | 0.600 × 0.600 × 0.809 |

C518 的原车场景中，`zhuche/CarBounds` 的局部中心在根节点前方约 1.385 米。桌面自车模型已按车身居中，[DDS 解码](../src/services/sr_dds_decoder.cppm)将目标、道路和规划轨迹一起换算到车身中心坐标系。纵距向前为正，横距向左为正，渲染坐标为 `(-横距, 0, 1.385 - 纵距)`，单位为米。此偏移取自原车模型，尚未通过实车测距标定。已经居中的场景帧不再平移。

proto3 省略的单轴坐标和朝向按零读取，ID 为零或原始纵横距均为零的目标不绘制。感知长宽仅供诊断，不用于推断车型、缩放模型或移动目标。画面中的车身边缘不能用于测距。分屏和挡位只改变取景。

`LineM.lane_type` 为 11 时绘制地面边缘，12 为护栏，13 为路沿，14 为墙。护栏只沿上报的连续有效点绘制，断点处不连线。立柱间距、横杆高度和墙高是显示样式，不能当作测量值。

## 顶栏 · 蜂窝网络与记录仪

[L06Status.kt](../android/kotlin/status/L06Status.kt) 每 2 秒采样，6 秒没有新一轮结果时清空本轮车端状态。

| 来源 | 数据与取值 |
| --- | --- |
| T-Box | `com.incall.SVR_MNG_SERVICE` 事务 6 获取 `com.incall.tbox.service`。事务 62 的 1–4 对应 2G–5G，事务 63 返回 0–4 格。缺失时用系统电话回调 |
| [EVS 记录仪](../android/kotlin/shell/DvrMonitor.kt) | 已授权的本机 ADB 助手读取 `com.changan.evs.appservice` 的循环录制状态。仅确认录制时亮红点，样本满 15 秒或助手断开时未知 |

## 其他车型 · Android Car 标准属性

| 数据 | SDK 34 属性与 ID | 取值与计算 |
| --- | --- | --- |
| 综合续航 | `RANGE_REMAINING` 291504904 | `round(raw / 1000)` km，不用于估算到达电量 |
| 剩余电量 | `EV_BATTERY_LEVEL` 291504905 | `round(100 × 剩余 Wh / 容量 Wh)` %，容量须为正且不小于剩余量 |
| 电池容量 | `EV_CURRENT_BATTERY_CAPACITY` 291504909、`INFO_EV_BATTERY_CAPACITY` 291504390 | 优先当前容量，缺失时取标称容量 |
| 选挡 | `GEAR_SELECTION` 289408000 | 4 = P，2 = R，1 = N，8 = D |
| 大灯 | `HEADLIGHTS_STATE` 289410560 | 0 关，1 或 2 开 |
| 车外温度 | `ENV_OUTSIDE_TEMPERATURE` 291505923 | −80 至 90 °C，四舍五入取整 |

[标准空调](../android/kotlin/hvac/HvacService.kt)需 `CONTROL_CAR_CLIMATE` 权限。按车辆分区订阅 `HVAC_TEMPERATURE_SET`、`HVAC_FAN_SPEED`、`HVAC_DEFROSTER`、`HVAC_AC_ON`、`HVAC_POWER_ON` 和 `HVAC_RECIRC_ON`。
