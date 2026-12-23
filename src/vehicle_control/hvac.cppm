// 空调服务：逐项暴露显示值和可调状态，处理“本地预测 → 车辆读回确认，超时或失败则回退”。
// 平台的一轮读回经 native_bridge 一次交给 publish_round()，各项在同一次 UI 任务里更新，
// 界面不会看到半新半旧的组合。

module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.vehicle_control.hvac;

import std;
import yuri.core;
import yuri.ui;
import deepal.constants.timing;
import deepal.app.scheduler;
import deepal.app.platform;

export namespace deepal {

using yuri::Signal;
using yuri::ui::Property;

/** 空调的八个可调项，顺序与平台一轮读回的数组一致。 */
enum class HvacField : std::size_t { Driver, Passenger, Fan, Front, Rear, Ac, Power, Recirc };

/** 温度显示文字；半度为 -1 时显示占位。 */
std::string temperature(int half);

/** 空调服务。所有属性在 UI 线程读写，平台上报经 native_bridge 切到 UI 线程。 */
class HvacService {
public:
  /**
   * 显示值：有本地预测时为预测值，否则为车辆读回，-1 表示未读到。
   * 温度按半度存储；开关 0/1 为关/开；内循环 0 外循环、1 内循环、2 自动。
   */
  Property<int> driver { -1 }, passenger { -1 }, fan { -1 }, front { -1 }, rear { -1 }, ac { -1 },
    power { -1 }, recirc { -1 };
  Property<unsigned> writable { 0 }; // 可调位图，第 n 位对应 HvacField(n)
  Property<std::string> diagnostic;  // 不可用原因或连接说明

  /** 控制失败提示，参数是提示文字；UI 线程发射。 */
  Signal<const std::string &> failed;

  /** 该项当前是否可调：有读数且平台允许写。 */
  [[nodiscard]] yuri::ui::Expression<bool> adjustable(HvacField field) const;

  /** 该项的显示值属性，供界面逐项绑定。 */
  [[nodiscard]] const Property<int> &value(HvacField field) const;

  /** 该项的显示值属性，供界面逐项绑定。 */
  [[nodiscard]] Property<int> &value(HvacField field) {
    return const_cast<Property<int> &>(std::as_const(*this).value(field));
  }

  /**
   * 请求把一项空调调节一步。命令只发送一次：界面先显示预测值，车辆读回后确认，
   * 2 秒内没有读回或平台报错则回退到读回值并提示。
   * @param key 空调字段名，与平台一致
   * @param delta 调节增量；开关类填 0 表示切换
   * @return 命令是否已交给平台
   */
  bool adjust(std::string_view key, int delta = 0);

  /** 平台上报一轮读回：八个读数、可调位图和各项单次调节的步长。 */
  void
  publish_round(const std::array<int, 8> &values, unsigned mask, const std::array<int, 8> &steps);

  /** 平台上报状态说明。 */
  void publish_diagnostic(std::string text) {
    diagnostic = std::move(text);
  }

  /** 平台报告一次控制失败；只有仍在等待该项该目标值时才回退并提示。 */
  void report_error(std::string_view key, int target, std::string message);

  /** 创建服务；Windows 预览写入设计稿数值。 */
  HvacService();

private:
  /** 本地预测后等待车辆读回的目标。 */
  struct Pending {
    int target = -1;           // 等待确认的界面目标值
    Scheduler::Handle timeout; // 超时回退任务
  };

  /** 结束一项的预测：取消超时任务，显示值回到读回值。 */
  void settle(std::size_t index);
  /** 把一次命令交给平台。 */
  bool send(std::string_view key, int target);

  std::array<int, 8> readback_ { -1, -1, -1, -1, -1, -1, -1, -1 }; // 最近一轮车辆读回值
  std::array<int, 8> steps_ { 1, 1, 1, 1, 1, 1, 1, 1 };            // 各项单次调节的界面单位步长
  std::array<std::optional<Pending>, 8> pending_;                  // 等待读回确认的预测
};

HvacService &hvac();

} // namespace deepal

namespace deepal {

constexpr std::array<std::string_view, 8> kClimateKeys { "driver", "passenger", "fan",   "front",
                                                         "rear",   "ac",        "power", "recirc" };
constexpr std::array<std::string_view, 8> kClimateNames {
  "主驾温度", "副驾温度", "风量", "前挡除霜", "后窗除霜", "A/C", "空调电源", "空气循环"
};

int climate_index(const std::string_view key) {
  const auto found = std::ranges::find(kClimateKeys, key);
  return found == kClimateKeys.end() ? -1 : static_cast<int>(found - kClimateKeys.begin());
}

/** 与车机 L06Hvac.target 使用同一套界面目标规则；value 为当前显示值。 */
std::optional<int>
predicted_target(const int value, const int index, const int delta, const int step) {
  switch (index) {
    case 0:
    case 1: {
      const int next = value + delta * step;
      if ((delta != 1 && delta != -1) || value < 35 || value > 65 || next < 35 || next > 65) {
        return std::nullopt;
      }
      return next;
    }
    case 2: {
      const int next = value + delta;
      if ((delta != 1 && delta != -1) || value < 0 || value > 8 || next < 0 || next > 8) {
        return std::nullopt;
      }
      return next;
    }
    case 7:
      if (delta != 0 || value < 0 || value > 2) {
        return std::nullopt;
      }
      return value == 1 ? 0 : 1;
    default:
      if (delta != 0 || (value != 0 && value != 1)) {
        return std::nullopt;
      }
      return 1 - value;
  }
}

std::string temperature(const int half) {
  return half < 0 ? "--°" : std::format("{:.1f}°", half * .5f);
}

yuri::ui::Expression<bool> HvacService::adjustable(const HvacField field) const {
  const unsigned bit = 1u << static_cast<unsigned>(field);
  return combine(value(field), writable, [bit](const int value, const unsigned mask) {
    return value >= 0 && (mask & bit) != 0;
  });
}

bool HvacService::adjust(const std::string_view key, const int delta) {
  const int index = climate_index(key);
  if (index < 0) {
    failed.emit("不支持该空调操作");
    return false;
  }
  const auto field = static_cast<HvacField>(index);
  auto &shown = value(field);
  if (!adjustable(field).get()) {
    failed.emit("该空调项当前不可调节");
    return false;
  }
  const auto target = predicted_target(
    shown.get(), index, delta, std::max(1, steps_[static_cast<std::size_t>(index)])
  );
  if (!target) {
    failed.emit("已到调节范围边界");
    return false;
  }
  if (!send(key, *target)) {
    failed.emit("未发送空调指令，请检查车机连接");
    return false;
  }
  shown = *target;
#ifdef __ANDROID__
  // 车辆读回由平台独立完成；2 秒内没有确认就回退。
  const auto slot = static_cast<std::size_t>(index);
  auto &pending = pending_[slot];
  pending.emplace();
  pending->target = *target;
  pending->timeout = scheduler().after(kClimateConfirmTimeout, [this, slot] {
    if (!pending_[slot]) {
      return;
    }
    settle(slot);
    failed.emit(std::format("{}未在 2 秒内回报，请检查车辆状态", kClimateNames[slot]));
  });
#endif
  return true;
}

bool HvacService::send(const std::string_view key, const int target) {
#ifdef __ANDROID__
  return with_host([&](JNIEnv *env, jobject activity) {
    const auto id =
      env->GetMethodID(env->GetObjectClass(activity), "climateCommand", "(Ljava/lang/String;I)Z");
    return id
           && env->CallBooleanMethod(
             activity, id, env->NewStringUTF(std::string(key).c_str()), target
           );
  });
#elif defined(_WIN32)
  // 预览没有车辆读回，命令直接写进读回值。
  if (key == "driver" || key == "passenger") {
    if (target < 35 || target > 65) {
      return false;
    }
    (key == "driver" ? readback_[0] : readback_[1]) = target;
  } else if (key == "fan") {
    if (target < 0 || target > 8) {
      return false;
    }
    readback_[2] = target;
  } else if (key == "front" || key == "rear" || key == "ac" || key == "power" || key == "recirc") {
    if (target < 0 || target > 1) {
      return false;
    }
    readback_[static_cast<std::size_t>(climate_index(key))] = target;
  } else {
    return false;
  }
  return true;
#else
  static_cast<void>(key);
  static_cast<void>(target);
  return false;
#endif
}

void HvacService::publish_round(
  const std::array<int, 8> &values,
  const unsigned mask,
  const std::array<int, 8> &steps
) {
  for (std::size_t index = 0; index < values.size(); ++index) {
    readback_[index] = values[index];
    steps_[index] = steps[index];
    auto &pending = pending_[index];
    if (pending && pending->target == values[index]) {
      pending.reset();
    }
  }
  // 没有预测值的项跟随读回；等待确认的项保持预测值。
  for (std::size_t index = 0; index < values.size(); ++index) {
    if (!pending_[index]) {
      value(static_cast<HvacField>(index)) = readback_[index];
    }
  }
  writable = mask;
}

void HvacService::report_error(const std::string_view key, const int target, std::string message) {
  const int index = climate_index(key);
  if (index < 0) {
    return;
  }
  const auto slot = static_cast<std::size_t>(index);
  auto &pending = pending_[slot];
  if (!pending || pending->target != target) {
    return;
  }
  settle(slot);
  if (!message.empty()) {
    failed.emit(message);
  }
}

HvacService::HvacService() {
#ifdef _WIN32
  // Windows 预览沿用设计稿数值；这些初值不编入车机 APK。
  readback_ = { 47, 48, 3, 0, 0, 1, 1, 0 };
  for (std::size_t index = 0; index < readback_.size(); ++index) {
    value(static_cast<HvacField>(index)) = readback_[index];
  }
  writable = 255;
  diagnostic = "Windows 设计预览";
#endif
}

const Property<int> &HvacService::value(const HvacField field) const {
  switch (field) {
    case HvacField::Driver: return driver;
    case HvacField::Passenger: return passenger;
    case HvacField::Fan: return fan;
    case HvacField::Front: return front;
    case HvacField::Rear: return rear;
    case HvacField::Ac: return ac;
    case HvacField::Power: return power;
    default: return recirc;
  }
}

void HvacService::settle(const std::size_t index) {
  pending_[index].reset();
  value(static_cast<HvacField>(index)) = readback_[index];
}

HvacService &hvac() {
  return *yuri::injector->get_required_service<HvacService>();
}

} // namespace deepal
