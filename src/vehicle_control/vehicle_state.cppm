// 车辆状态服务：每项状态单独一个 Property，由平台上报驱动，界面逐项绑定。
// 读不到的数据保持约定的缺省值：数值为 -1，挡位未知，温度为空。

export module deepal.vehicle_control.vehicle_state;

import std;
import yuri.core;
import yuri.ui;

export namespace deepal {

using yuri::ui::Property;

/** 挡位的 VehicleGear 位值；只收录原厂已用的四个值，其余按未知处理。 */
enum class Gear : int { Unknown = -1, Park = 4, Reverse = 2, Neutral = 1, Drive = 8 };

/** 挡位字母；未知挡位为空串。 */
std::string_view gear_label(Gear gear);

/** 把平台上报的 VehicleGear 位值转成挡位；不在已知范围内的值按未知处理。 */
Gear gear_from_code(int code);

/** 车辆状态服务。所有属性在 UI 线程读写，平台上报经 native_bridge 切到 UI 线程。 */
class VehicleStateService {
public:
  Property<int> speed_kph { -1 };                     // 仪表车速，km/h，-1 表示不可用
  Property<Gear> gear { Gear::Unknown };              // 选挡，原厂挡位，其次 Android Car GEAR_SELECTION
  Property<int> current_gear { -1 };                  // CURRENT_GEAR 原值，只记录，不解释
  Property<int> range_km { -1 };                      // 剩余续航里程，km
  Property<int> battery { -1 };                       // 动力电池电量，%
  Property<float> charge_km { -1.f };                 // 自充电起里程，km
  Property<float> charge_consumption { -1000.f };     // 自充电起平均电耗，kWh/100km，允许负值，-1000 表示未上报
  Property<int> lamps { -1 };                         // 前大灯：1 开启，0 关闭，-1 未知
  Property<int> brake { -1 }; // 制动灯，-1 表示没有有效读数
  Property<int> turn_left { -1 };                     // 左转向灯：1 开启，0 关闭，-1 未知
  Property<int> turn_right { -1 };                    // 右转向灯：1 开启，0 关闭，-1 未知
  Property<std::optional<int>> outside { std::nullopt }; // 车外摄氏温度，允许负值

  /** 初始化车辆状态，Windows 预览使用模拟数据。 */
  VehicleStateService();

#ifdef _WIN32
  /** 切换演示大灯并返回新状态。 */
  bool toggle_lamps();
#endif
};

VehicleStateService &vehicle();

} // namespace deepal

namespace deepal {

std::string_view gear_label(const Gear gear) {
  switch (gear) {
    case Gear::Park:
      return "P";
    case Gear::Reverse:
      return "R";
    case Gear::Neutral:
      return "N";
    case Gear::Drive:
      return "D";
    default:
      return "";
  }
}

Gear gear_from_code(const int code) {
  switch (code) {
    case 4:
      return Gear::Park;
    case 2:
      return Gear::Reverse;
    case 1:
      return Gear::Neutral;
    case 8:
      return Gear::Drive;
    default:
      return Gear::Unknown;
  }
}

VehicleStateService::VehicleStateService() {
#ifdef _WIN32
  speed_kph = 0;
  range_km = 428;
  battery = 82;
  charge_km = 126.4f;
  charge_consumption = 12.8f;
  gear = Gear::Park;
  lamps = 1;
  brake = 0;
  turn_left = 0;
  turn_right = 0;
  outside = 26;
#endif
}

#ifdef _WIN32
bool VehicleStateService::toggle_lamps() {
  lamps = lamps.get() == 1 ? 0 : 1;
  return lamps.get() != 0;
}
#endif

VehicleStateService &vehicle() {
  return *yuri::injector->get_required_service<VehicleStateService>();
}

} // namespace deepal
