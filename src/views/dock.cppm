export module deepal.views.dock;

import std;
import yuri.ui;
import deepal.controls;
import deepal.app.shell_state;
import deepal.services.appearance;
import deepal.vehicle_control.hvac;

using namespace yuri::ui;
using layout::Insets;

export namespace deepal {

/** 左右分区空调和居中应用启动栏。 */
class Dock final : public Widget {
public:
  /**
   * 挂载常驻触控按钮。
   * @param parent 主界面根节点
   */
  explicit Dock(Widget *parent);
};

} // namespace deepal

namespace deepal {

Dock::Dock(Widget *parent) : Widget(parent) {
  const auto key = [](const std::string_view name, std::function<void()> click, const float size = 60) {
    return tap(std::move(click), icon(name, size, 0xff171834, 0xfff4f7ff).center()).fixed_size(88, 88).vcenter();
  };
  const auto app = [](const std::string_view name, std::function<void()> click) {
    return tap(std::move(click), icon(name, kDockAppSize, 0xff171834, 0xfff4f7ff).radius(kDockAppRadius))
      .fixed_size(kDockAppSize, kDockAppSize).vcenter();
  };
  const auto divider = [] { return dsl::Border().background(tone(0x1f1c3047, 0x33dceaff)).fixed_size(2, 60).vcenter(); };
  const auto climate = [] { shell().open(Sheet::Climate); };
  auto &state = hvac();
  // 对应设计稿左右各 744 的区域：五个 88 热区、110 度数、2 分隔线、六段 32 间距。
  const auto zone = [&](const std::string_view name, const HvacField field) {
    auto &value = state.value(field);
    const auto degrees = value.map([](const int half) { return temperature(half); });
    const auto writable = state.adjustable(field);
    const auto opacity = writable.map([](bool enabled) { return enabled ? 1.f : .42f; });
    const auto arrow = [&](int delta) {
      return tap([name, delta] { hvac().adjust(name, delta); },
                 icon(delta < 0 ? "left" : "right", 40, style::kInk, style::kInkDark).opacity(opacity).center())
        .fixed_size(88, 88).vcenter().enabled(writable);
    };
    return dsl::HBox(32).flex(0)(
      arrow(-1),
      tap(climate, label(degrees, 48).font(desktop_font(48, false, true))).fixed_size(130, 88).margin(Insets(-10, 0)).vcenter(),
      arrow(1)
    );
  };
  const auto seats = [] { shell().request(ShellAction::OpenSeats); };
  const auto front = combine(state.front, appearance().dark, [](const int front, const bool dark) {
    const auto tint = front == 1 ? (dark ? 0xff77baffu : style::kPrimary) : (dark ? style::kInkDark : style::kInk);
    return image("icons/defrost", tint);
  });
  // 前挡除霜点亮或可调时保持清晰，否则与不可用项一样变淡。
  const auto front_opacity = combine(state.front, state.adjustable(HvacField::Front), [](const int front, const bool writable) {
    return front == 1 || writable ? 1.f : .42f;
  });
  dsl::HBox().padding(Insets(32, 0))(
    dsl::HBox(32).fixed_size(744, kDockHeight)(
      key("home", [] { shell().request(ShellAction::Home); }), divider(), zone("driver", HvacField::Driver),
      key("seat", seats), key("fan", climate)
    ),
    dsl::VBox(),
    dsl::HBox(kDockAppGap).flex(0)(
      app("performance", [] { shell().performance = !shell().performance.get(); }),
      app("mapApp", [] { shell().request(ShellAction::OpenMap); }),
      app("musicApp", [] { shell().request(ShellAction::OpenMusic); }),
      app("settings", [] { shell().settings = !shell().settings.get(); }),
      app("apps", [] { shell().open(Sheet::Apps); })
    ),
    dsl::VBox(),
    dsl::HBox(32).fixed_size(744, kDockHeight)(
      tap([] { hvac().adjust("front"); }, dsl::Image().source(front).fixed_size(60, 60).center().opacity(front_opacity))
        .fixed_size(88, 88).vcenter()
        .enabled(state.adjustable(HvacField::Front)),
      key("seatRight", seats),
      zone("passenger", HvacField::Passenger),
      divider(), key("volume", [] { shell().open(Sheet::Volume); })
    )
  ).mount(this);
}

} // namespace deepal
