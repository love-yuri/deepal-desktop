// 车辆状态服务：每项状态单独一个 Property，由平台上报驱动，界面逐项绑定。
// 读不到的数据保持约定的缺省值：数值为 -1，挡位未知，温度为空。

export module deepal.vehicle_control.vehicle_state;

import std;
import yuri.core;
import yuri.ui;
import deepal.app.scheduler;
import deepal.constants.timing;

export namespace deepal {

using yuri::ui::Property;

/** 挡位的 VehicleGear 位值；只收录原厂已用的四个值，其余按未知处理。 */
enum class Gear : int { Unknown = -1, Park = 4, Reverse = 2, Neutral = 1, Drive = 8 };

/** 仪表充放电状态灯。 */
enum class PowerFlow { Unknown, Idle, Charging, Discharging };

/**
 * 按主驾、副驾、左后、后排中间、右后的顺序列出告警座位。
 * @param mask 低五位为告警座位，-1 表示读数不完整且未收到告警
 * @return 座位列表或当前数据状态
 */
std::string belt_seats(int mask);

/**
 * 充放电提示文案。
 * @param flow 当前状态
 * @return 顶栏与通知面板共用的文字
 */
std::string_view power_flow_label(PowerFlow flow);

/** 挡位字母；未知挡位为空串。 */
std::string_view gear_label(Gear gear);

/** 把平台上报的 VehicleGear 位值转成挡位；不在已知范围内的值按未知处理。 */
Gear gear_from_code(int code);

/** 车辆状态服务。所有属性在 UI 线程读写，平台上报经 native_bridge 切到 UI 线程。 */
class VehicleStateService {
public:
  Property<int> speed_kph { -1 };                 // 仪表车速，km/h，-1 表示不可用
  Property<Gear> gear { Gear::Unknown };          // 选挡，原厂挡位，其次 Android Car GEAR_SELECTION
  Property<int> current_gear { -1 };              // CURRENT_GEAR 原值，只记录，不解释
  Property<int> range_km { -1 };                  // 剩余续航里程，km
  Property<int> battery { -1 };                   // 动力电池电量，%
  Property<float> charge_km { -1.f };             // 自充电起里程，km
  Property<float> charge_consumption { -1000.f }; // 自充电起电耗，允许负值，-1000 未上报
  Property<int> lamps { -1 };                     // 近光灯：1 开启，0 关闭，-1 未知
  Property<int> high_beam { -1 };                 // 远光灯：1 开启，0 关闭，-1 未知
  Property<int> auto_hold { -1 };                 // 自动驻车：1 驻车中，0 未驻车，-1 未知
  Property<int> brake { -1 };                     // 制动灯，-1 表示没有有效读数
  Property<int> turn_left { -1 };                 // 左转向灯：1 开启，0 关闭，-1 未知
  Property<int> turn_right { -1 };                // 右转向灯：1 开启，0 关闭，-1 未知
  Property<int> belt_warnings { -1 };             // 未系安全带的座位掩码
  Property<PowerFlow> power_flow { PowerFlow::Unknown }; // 充电与外放电提示
  Property<std::optional<int>> outside { std::nullopt }; // 车外摄氏温度，允许负值

  /** 初始化车辆状态，Windows 预览使用模拟数据。 */
  VehicleStateService();

  /**
   * 处理两路独立的充放电灯回调，仅延迟确认熄灭，失效或切换方向时立即更新。
   * @param light 充电灯或外放电灯
   * @param value 1 点亮，0 熄灭，-1 不可用
   */
  void set_power_light(PowerFlow light, int value);

private:
  int charging_ = -1;            // 充电状态灯
  int discharging_ = -1;         // 外放电状态灯
  Scheduler::Handle power_hold_; // 等待下一次点亮
};

VehicleStateService &vehicle();

} // namespace deepal

namespace deepal {

std::string belt_seats(const int mask) {
  if (mask <= 0 || mask > 31) {
    return mask == 0 ? "无告警" : "不可用";
  }
  // 同排多人告警时合并位置，避免大字号下超出通知面板。
  constexpr std::string_view kFront[] { "", "主驾", "副驾", "前排" };
  constexpr std::string_view kRear[] { "",         "后排左座", "后排中座",       "后排左座和中座",
                                       "后排右座", "后排两侧", "后排中座和右座", "后排" };
  const auto front = kFront[mask & 3];
  const auto rear = kRear[mask >> 2];
  return std::format("{}{}{}", front, front.empty() || rear.empty() ? "" : "、", rear);
}

std::string_view power_flow_label(const PowerFlow flow) {
  switch (flow) {
    case PowerFlow::Charging: return "充电中";
    case PowerFlow::Discharging: return "外放电中";
    case PowerFlow::Idle: return "未充放电";
    default: return "不可用";
  }
}

std::string_view gear_label(const Gear gear) {
  switch (gear) {
    case Gear::Park: return "P";
    case Gear::Reverse: return "R";
    case Gear::Neutral: return "N";
    case Gear::Drive: return "D";
    default: return "";
  }
}

Gear gear_from_code(const int code) {
  switch (code) {
    case 4: return Gear::Park;
    case 2: return Gear::Reverse;
    case 1: return Gear::Neutral;
    case 8: return Gear::Drive;
    default: return Gear::Unknown;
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
  lamps = 0;
  high_beam = 0;
  auto_hold = 0;
  brake = 0;
  turn_left = 0;
  turn_right = 0;
  belt_warnings = 0;
  set_power_light(PowerFlow::Charging, 0);
  set_power_light(PowerFlow::Discharging, 0);
  outside = 26;
#endif
}

void VehicleStateService::set_power_light(const PowerFlow light, const int value) {
  auto &lamp = light == PowerFlow::Charging ? charging_ : discharging_;
  if (lamp == value) {
    return;
  }
  lamp = value;
  if (charging_ == 1 || discharging_ == 1) {
    power_hold_.cancel();
    // 切换期间两路都亮时无法确认方向，等另一侧回报。
    power_flow = charging_ == discharging_ ? PowerFlow::Unknown :
                 charging_ == 1            ? PowerFlow::Charging :
                                             PowerFlow::Discharging;
    return;
  }
  const auto inactive = [this] {
    power_flow = charging_ == 0 && discharging_ == 0 ? PowerFlow::Idle : PowerFlow::Unknown;
  };
  // C518 外放电时状态灯反复上报 1、0，灭灯约一秒。保留图标，避免整组反复移位。
  if (
    (power_flow.get() == PowerFlow::Charging && charging_ == 0)
    || (power_flow.get() == PowerFlow::Discharging && discharging_ == 0)
  ) {
    if (!power_hold_.pending()) {
      power_hold_ = scheduler().after(kPowerLinger, inactive);
    }
    return;
  }
  power_hold_.cancel();
  inactive();
}

VehicleStateService &vehicle() {
  return *yuri::injector->get_required_service<VehicleStateService>();
}

} // namespace deepal
