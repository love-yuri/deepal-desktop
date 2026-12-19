export module deepal.bar_state;

import std;
import yuri.core;
import yuri.ui;
import deepal.controls;

export namespace deepal {

/** 常驻控制栏可打开的面板。 */
enum class Sheet { Notifications, Profile, Climate, Volume, Phone, Apps };

/** 顶栏、底栏和控制弹层共享的交互状态。 */
struct BarState {
  yuri::ui::Property<Sheet> sheet {Sheet::Notifications}; // 当前内容
  yuri::ui::Property<int> driver {47};                    // 主驾设定温度，以半度为单位
  yuri::ui::Property<int> passenger {47};                 // 副驾设定温度，以半度为单位

  /**
   * 打开或替换当前控制面板。
   * @param target 要显示的内容
   */
  void open(Sheet target);

  /** 关闭控制面板，恢复地图可见性。 */
  void close();

  /**
   * 分区调温，仅 Windows 允许本地模拟。
   * @param zone 主驾或副驾的温度属性
   * @param delta 半度级数
   */
  void step(yuri::ui::Property<int> &zone, int delta);
};

/** 获取当前桌面的控制栏状态。 */
BarState &bar_state();

/**
 * 格式化底栏与控制弹层的温度。
 * @param half 以半度为单位的设定值
 */
std::string temperature(int half);

} // namespace deepal

namespace deepal {

BarState &bar_state() {
  return *yuri::injector->get_required_service<BarState>();
}

std::string temperature(const int half) {
#ifdef _WIN32
  return std::format("{:.1f}°", half * .5f);
#else
  return "--°";
#endif
}

void BarState::open(const Sheet target) {
  sheet = target;
  desktop().modal = true;
}

void BarState::close() {
  desktop().modal = false;
}

void BarState::step(yuri::ui::Property<int> &zone, const int delta) {
#ifdef _WIN32
  zone = std::clamp(zone.get() + delta, 32, 64);
#else
  desktop().command("空调控制尚未接入，未下发温度");
#endif
}

} // namespace deepal
