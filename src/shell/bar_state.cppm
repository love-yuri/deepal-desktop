export module deepal.bar_state;

import std;
import yuri.core;
import yuri.ui;
import deepal.controls;
import deepal.climate;

export namespace deepal {

enum class Sheet { Notifications, Profile, Climate, Volume, Phone, Apps, Debug };

/** 顶栏、底栏和控制浮层共享平台读回值。 */
struct BarState {
  yuri::ui::Property<Sheet> sheet {Sheet::Notifications};
  yuri::ui::Property<ClimateData> climate;

  /** 打开或替换当前控制面板。 */
  void open(Sheet target);

  /** 关闭控制面板，恢复地图可见性。 */
  void close();

  /** 请求一档调节或一次切换；不在本地预测车辆状态。 */
  void control(std::string_view key, int delta = 0);
};

BarState &bar_state();
std::string temperature(int half);

} // namespace deepal

namespace deepal {

BarState &bar_state() {
  return *yuri::injector->get_required_service<BarState>();
}

std::string temperature(const int half) {
  return half < 0 ? "--°" : std::format("{:.1f}°", half * .5f);
}

void BarState::open(const Sheet target) {
  sheet = target;
  desktop().modal = true;
}

void BarState::close() {
  desktop().modal = false;
}

void BarState::control(const std::string_view key, const int delta) {
  if (climate_command(key, delta)) return;
  const auto &reason = climate.get().diagnostic;
  desktop().command(reason.empty() ? "空调控制不可用，未下发指令" : reason);
}

} // namespace deepal
