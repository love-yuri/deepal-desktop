export module deepal.dock;

import std;
import yuri.ui;
import deepal.controls;
import deepal.climate;
import deepal.bar_state;

using namespace yuri::ui;
using layout::Insets;

export namespace deepal {

/** 左右分区空调和居中应用启动栏。 */
class Dock final : public Widget {
public:
  /**
   * 挂载常驻触控按钮。
   * @param parent 座舱根节点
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
    return tap(std::move(click), icon(name, 96, 0xff171834, 0xfff4f7ff).radius(26)).fixed_size(96, 96).vcenter();
  };
  const auto divider = [] { return dsl::Border().background(tone(0x1f1c3047, 0x33dceaff)).fixed_size(2, 60).vcenter(); };
  const auto climate = [] { bar_state().open(Sheet::Climate); };
  const auto &state = bar_state().climate;
  // 对应设计稿左右各 744 的区域：五个 88 热区、110 度数、2 分隔线、六段 32 间距。
  const auto zone = [&](std::string_view name, int ClimateData::*field) {
    const auto degrees = state.map([field](const ClimateData &data) { return temperature(data.*field); });
    const auto writable = state.map([field](const ClimateData &data) { return data.can_change(field); });
    const auto opacity = writable.map([](bool enabled) { return enabled ? 1.f : .42f; });
    const auto arrow = [&](int delta) {
      return tap([name, delta] { bar_state().control(name, delta); },
                 icon(delta < 0 ? "left" : "right", 40, style::kInk, style::kInkDark).opacity(opacity).center())
        .fixed_size(88, 88).vcenter().enabled(writable);
    };
    return dsl::HBox(32).flex(0)(
      arrow(-1),
      tap(climate, label(degrees, 48).font(desktop_font(48, false, true))).fixed_size(130, 88).margin(Insets(-10, 0)).vcenter(),
      arrow(1)
    );
  };
  const auto seats = [] { desktop().command("@seats"); };
  const auto front = combine(state, desktop().dark, [](const ClimateData &data, bool dark) {
    const auto tint = data.front == 1 ? (dark ? 0xff77baffu : style::kPrimary) : (dark ? style::kInkDark : style::kInk);
    return image("icons/defrost", tint);
  });
  dsl::HBox().padding(Insets(32, 0))(
    dsl::HBox(32).fixed_size(744, 162)(
      key("home", [] { desktop().command("@home"); }), divider(), zone("driver", &ClimateData::driver),
      key("seat", seats), key("fan", climate)
    ),
    dsl::VBox(),
    dsl::HBox(54).flex(0)(
      app("performance", [] { desktop().performance = !desktop().performance.get(); }),
      app("mapApp", [] { desktop().command("@map"); }),
      app("musicApp", [] { desktop().command("@music"); }),
      app("settings", [] { bar_state().open(Sheet::Settings); }),
      app("apps", [] { bar_state().open(Sheet::Apps); })
    ),
    dsl::VBox(),
    dsl::HBox(32).fixed_size(744, 162)(
      tap([] { bar_state().control("front"); }, dsl::Image().source(front).fixed_size(60, 60).center()
          .opacity(state.map([](const ClimateData &data) { return data.front == 1 || data.can_change(&ClimateData::front) ? 1.f : .42f; })))
        .fixed_size(88, 88).vcenter()
        .enabled(state.map([](const ClimateData &data) { return data.can_change(&ClimateData::front); })),
      key("seatRight", seats),
      zone("passenger", &ClimateData::passenger),
      divider(), key("volume", [] { bar_state().open(Sheet::Volume); })
    )
  ).mount(this);
}

} // namespace deepal
