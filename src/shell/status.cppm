module;
#ifdef __ANDROID__
#include <time.h>
#endif

export module deepal.status;

import std;
import yuri.ui;
import deepal.controls;
import deepal.vehicle_data;
import deepal.bar_state;

using namespace yuri::ui;
using layout::Insets;

export namespace deepal {

/** 时钟、车况和系统入口。 */
class StatusBar final : public Widget {
public:
  /**
   * 挂载状态栏并订阅车辆快照。
   * @param parent 座舱根节点
   */
  explicit StatusBar(Widget *parent);

  /** 更新本地时间，桌面预览固定为设计稿时间。 */
  void tick();

private:
  Property<std::string> time_ {"09:41"}; // 24 小时制
};

} // namespace deepal

namespace deepal {

StatusBar::StatusBar(Widget *parent) : Widget(parent) {
  const auto outside = desktop().vehicle.map([](const VehicleData &data) {
    return data.outside ? std::format("{}°C", *data.outside) : std::string("--°C");
  });
  const auto gear = [](const std::string_view name) {
    const auto selected = desktop().vehicle.map([name](const VehicleData &data) { return data.gear == name; });
    return dsl::Layers().flex(0)(
      label(name, 36, 0xff171834, 0xfff4f7ff, true).visible(selected),
      label(name, 28, 0xff475364, 0xffc6d1df).visible(!selected).margin(Insets(0, 6, 0, 0))
    );
  };
  const auto lamp = combine(desktop().vehicle, desktop().dark, [](const VehicleData &data, const bool dark) {
    const auto color = data.lamps == 1 ? (dark ? 0xff56e5acu : 0xff008463u) : (dark ? 0xffc6d1dfu : 0xff475364u);
    return image("icons/lamps", data.lamps < 0 ? color & 0x66ffffffu : color);
  });
  const auto symbol = [](const std::string_view name) { return icon(name, 42, 0xff171834, 0xfff4f7ff).vcenter(); };
  dsl::HBox(36).padding(Insets(60, 0, 49, 0))(
    tap([] { desktop().command("@theme"); }, label(time_, 37.6f, 0xff171834, 0xfff4f7ff, true)).fixed_size(92, 68).vcenter(),
    dsl::HBox(14).flex(0)(icon("sun", 48).vcenter(), label(outside, 32)),
    dsl::Border().background(tone(0x1f1c3047, 0x33dceaff)).fixed_size(2, 36).vcenter(),
    dsl::HBox(18).flex(0)(gear("P"), gear("R"), gear("N"), gear("D")),
    dsl::Image().source(lamp).fixed_size(48, 48).vcenter(),
    dsl::VBox(),
    dsl::HBox(32).flex(0)(
      symbol("camera"), symbol("bluetooth"), symbol("wifi"),
      dsl::HBox(9).flex(0)(label("5G", 24), icon("signal", 40, 0xff171834, 0xfff4f7ff).vcenter()),
      tap([] { bar_state().open(Sheet::Notifications); }, symbol("bell").center()).fixed_size(68, 68).vcenter(),
      tap([] { bar_state().open(Sheet::Profile); }, icon("profile", 56).center()).fixed_size(68, 68).vcenter().margin(Insets(-14, 0, 0, 0))
    )
  ).mount(this);
}

void StatusBar::tick() {
#ifdef __ANDROID__
  const auto now = std::time(nullptr);
  std::tm local {};
  if (localtime_r(&now, &local)) time_ = std::format("{:02}:{:02}", local.tm_hour, local.tm_min);
#endif
}

} // namespace deepal
