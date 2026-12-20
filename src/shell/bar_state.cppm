export module deepal.bar_state;

import std;
import yuri.core;
import yuri.ui;
import deepal.controls;
import deepal.climate;
import deepal.wifi_host;

export namespace deepal {

enum class Sheet { Notifications, Profile, Climate, Volume, Phone, Apps, Settings, Wifi };

/** 顶栏、底栏和控制浮层共享平台读回值。 */
struct BarState {
  yuri::ui::Property<Sheet> sheet {Sheet::Notifications};
  yuri::ui::Property<ClimateData> climate;

  /** 打开或替换当前控制面板。 */
  void open(Sheet target);

  /**
   * 请求一档调节或一次切换，界面先显示预测值，读回后再确认。
   * @param key 空调字段名
   * @param delta 调节增量，开关填 0
   */
  void control(std::string_view key, int delta = 0);

  /**
   * 同步最近一轮车辆读回值并核对未确认的调节。
   * @param snapshot 车辆读回值
   */
  void sync(const ClimateData &snapshot);

private:
  /** 本地预测后等待车辆读回的目标。 */
  struct PendingClimate {
    int target = -1;
    std::chrono::steady_clock::time_point deadline;
  };

  std::array<std::optional<PendingClimate>, 8> pending_ {};
};

BarState &bar_state();
std::string temperature(int half);

} // namespace deepal

namespace deepal {

namespace {

using Clock = std::chrono::steady_clock;
constexpr auto kConfirmTimeout = std::chrono::seconds(2);
constexpr std::array<std::string_view, 8> kClimateKeys {
  "driver", "passenger", "fan", "front", "rear", "ac", "power", "recirc"
};
constexpr std::array<int ClimateData::*, 8> kClimateFields {
  &ClimateData::driver, &ClimateData::passenger, &ClimateData::fan, &ClimateData::front,
  &ClimateData::rear, &ClimateData::ac, &ClimateData::power, &ClimateData::recirc
};
constexpr std::array<std::string_view, 8> kClimateNames {
  "主驾温度", "副驾温度", "风量", "前挡除霜", "后窗除霜", "A/C", "空调电源", "空气循环"
};

int climate_index(const std::string_view key) {
  const auto found = std::ranges::find(kClimateKeys, key);
  return found == kClimateKeys.end() ? -1 : static_cast<int>(found - kClimateKeys.begin());
}

/** 与车机 L06Hvac.target 使用同一套界面目标规则。 */
std::optional<int> predicted_target(const ClimateData &data, const int index, const int delta) {
  const int value = data.*(kClimateFields[index]);
  switch (index) {
    case 0:
    case 1: {
      const int step = std::max(1, data.steps[index]);
      const int next = value + delta * step;
      if ((delta != 1 && delta != -1) || value < 35 || value > 65 || next < 35 || next > 65) return std::nullopt;
      return next;
    }
    case 2: {
      const int next = value + delta;
      if ((delta != 1 && delta != -1) || value < 0 || value > 8 || next < 0 || next > 8) return std::nullopt;
      return next;
    }
    case 7:
      if (delta != 0 || value < 0 || value > 2) return std::nullopt;
      return value == 1 ? 0 : 1;
    default:
      if (delta != 0 || (value != 0 && value != 1)) return std::nullopt;
      return 1 - value;
  }
}

} // namespace

BarState &bar_state() {
  return *yuri::injector->get_required_service<BarState>();
}

std::string temperature(const int half) {
  return half < 0 ? "--°" : std::format("{:.1f}°", half * .5f);
}

void BarState::open(const Sheet target) {
  if (target == Sheet::Wifi) wifi_refresh();
  sheet = target;
  desktop().modal = true;
}

void BarState::control(const std::string_view key, const int delta) {
  const int index = climate_index(key);
  if (index < 0) {
    desktop().command("不支持该空调操作");
    return;
  }
  const auto current = climate.get();
  const auto field = kClimateFields[index];
  if (!current.can_change(field)) {
    desktop().command("该空调项当前不可调节");
    return;
  }
  const auto target = predicted_target(current, index, delta);
  if (!target) {
    desktop().command("已到调节范围边界");
    return;
  }
  if (!climate_command(key, *target)) {
    desktop().command("未发送空调指令，请检查车机连接");
    return;
  }
  pending_[index] = PendingClimate {*target, Clock::now() + kConfirmTimeout};
  auto displayed = current;
  displayed.*field = *target;
  climate.set(std::move(displayed));
}

void BarState::sync(const ClimateData &snapshot) {
  for (const auto &error : take_climate_errors()) {
    const int index = climate_index(error.key);
    if (index < 0 || !pending_[index] || pending_[index]->target != error.target) continue;
    pending_[index].reset();
    if (!error.message.empty()) desktop().command(error.message);
  }
  const auto now = Clock::now();
  for (int index = 0; index < static_cast<int>(kClimateFields.size()); ++index) {
    auto &pending = pending_[index];
    if (!pending) continue;
    if (snapshot.*(kClimateFields[index]) == pending->target) {
      pending.reset();
    } else if (now >= pending->deadline) {
      pending.reset();
      desktop().command(std::format("{}未在 2 秒内回报，请检查车辆状态", kClimateNames[index]));
    }
  }
  auto displayed = snapshot;
  for (int index = 0; index < static_cast<int>(kClimateFields.size()); ++index) {
    if (pending_[index]) displayed.*(kClimateFields[index]) = pending_[index]->target;
  }
  if (displayed != climate.get()) climate.set(std::move(displayed));
}

} // namespace deepal
