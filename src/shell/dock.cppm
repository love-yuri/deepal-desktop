export module deepal.dock;

import std;
import yuri.ui;
import deepal.controls;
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

private:
  /**
   * 创建座椅或除雾演示开关。
   * @param name 图标资源名
   * @param enabled 演示开关属性
   */
  dsl::Create toggle(std::string_view name, Property<bool> &enabled);

  Property<bool> driver_;    // 主驾座椅加热
  Property<bool> passenger_; // 副驾座椅加热
  Property<bool> defrost_;   // 前风挡除雾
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
  const auto zone = [&](Property<int> &degrees) {
    return dsl::HBox(32).flex(0)(
      key("left", [&degrees] { bar_state().step(degrees, -1); }, 40),
      tap(climate, label(degrees.map(temperature), 48).font(desktop_font(48, false, true))).fixed_size(116, 88).vcenter(),
      key("right", [&degrees] { bar_state().step(degrees, 1); }, 40)
    );
  };
  dsl::HBox().padding(Insets(32, 0))(
    dsl::HBox(32).fixed_size(744, 162)(
      key("home", [] { desktop().command("@home"); }), divider(), zone(bar_state().driver),
      toggle("seat", driver_), key("fan", climate)
    ),
    dsl::VBox(),
    dsl::HBox(54).flex(0)(
      app("carApp", [] { desktop().command("@vehicle"); }),
      app("mapApp", [] { desktop().command("@map"); }),
      app("musicApp", [] { desktop().command("@music"); }),
      app("phoneApp", [] { bar_state().open(Sheet::Phone); }),
      app("apps", [] { bar_state().open(Sheet::Apps); })
    ),
    dsl::VBox(),
    dsl::HBox(32).fixed_size(744, 162)(
      toggle("defrost", defrost_), toggle("seatRight", passenger_), zone(bar_state().passenger),
      divider(), key("volume", [] { bar_state().open(Sheet::Volume); })
    )
  ).mount(this);
}

dsl::Create Dock::toggle(const std::string_view name, Property<bool> &enabled) {
  return tap([&enabled] {
#ifdef _WIN32
    enabled = !enabled.get();
#else
    desktop().command("车控尚未接入，未发送指令");
#endif
  }, dsl::Layers()(
    icon(name, 60, 0xff171834, 0xfff4f7ff).center().visible(!enabled),
    icon(name, 60, 0xff115fcc, 0xff77baff).center().visible(enabled)
  )).fixed_size(88, 88).vcenter().take();
}

} // namespace deepal
