export module deepal.vehicle;

import std;
import yuri.core;
import yuri.ui;
import yuri.graphics;
import deepal.controls;
import deepal.vehicle_data;

using namespace yuri::ui;
using layout::Alignment;
using layout::Insets;

export namespace deepal {

/** 左屏车辆状态、快捷控制和本次行程。 */
class Vehicle final : public Widget {
public:
  /**
   * 绑定车辆服务和桌面主题。
   * @param parent 分屏容器
   */
  explicit Vehicle(Widget *parent);

  /** 等比放置远景，操作区始终贴底。 */
  void layout_children() override;

private:
  /** 当前车速与单位。 */
  dsl::Create speed_info();

  /**
   * 创建一项车辆快捷操作。
   * @param index 控制项序号
   * @param name 资源名
   * @param title 操作名
   */
  dsl::Create shortcut(std::size_t index, std::string_view name, std::string_view title);

  /** 行程信息和分隔线。 */
  dsl::Create trip();

  VehicleSource &source_ = *yuri::injector->get_required_service<VehicleSource>(); // 平台车况
  Property<VehicleData> &data_ = desktop().vehicle;                               // 共享快照
  std::array<Property<bool>, 4> active_;                                          // 快捷项显示状态
  Widget *mountains_ = nullptr;                                                   // 远景
};

} // namespace deepal

namespace deepal {

constexpr float kWidePanel = 1100; // 面板达到此宽度切换宽布局

Vehicle::Vehicle(Widget *parent) : Widget(parent) {
  bind(data_, [this](const VehicleData &data) { active_[1] = data.lamps == 1; });
  dsl::mount_into(*this, dsl::VBox()(
    gradient(0xffcbdff5, 0xfff4faff, 0xff1d304a, 0xff537199).height(0).flex(34),
    gradient(0xfff4faff, 0xffc5d6e6, 0xff537199, 0xff394f68).height(0).flex(12),
    gradient(0xffc5d6e6, 0xfff1f6fd, 0xff394f68, 0xff222b38).height(0).flex(24),
    dsl::Border().background(tone(0xfff1f6fd, 0xff222b38)).height(0).flex(30)
  ));
  mountains_ = dsl::mount_into(*this, dsl::Image().image(image("mountains")).opacity(.34f));
  dsl::mount_into(*this, dsl::Layers()(
    speed_info(),
    dsl::Grid(4).width(1240).height(180).align(Alignment::BottomCenter).margin(Insets(34, 0, 34, 247))(
      shortcut(0, "trunk", "后备箱"), shortcut(1, "lamps", "大灯"),
      shortcut(2, "window", "车窗"), shortcut(3, "mirror", "后视镜")
    ),
    trip()
  ));
}

void Vehicle::layout_children() {
  const bool wide = width() >= kWidePanel;
  children_.front()->apply_layout_geometry(local_bounds());
  mountains_->apply_layout_geometry(yuri::graphics::Rect::make_xywh(0, wide ? 52.f : 140.f, width(), wide ? 460.f : 315.f));
  children_.back()->apply_layout_geometry(local_bounds());
  Widget::layout_children();
}

dsl::Create Vehicle::speed_info() {
  const auto speed = data_.map([](const VehicleData &data) {
    return data.speed_kph < 0 ? std::string("--") : std::to_string(data.speed_kph);
  });
  // 以数字 0 的字形高度固定底边，车速变化时单位不会上下跳动。
  constexpr float row_height = 184;
  constexpr float speed_size = 144;
  const auto font = desktop_font(speed_size, true, true);
  const float bottom = (row_height - yuri::graphics::text_bounds(font, "0").height()) / 2;
  return dsl::VBox(4).align(Alignment::TopLeft).margin(Insets(54, 44, 0, 0))(
    dsl::HBox(12).height(row_height).padding(Insets::from_bottom(bottom))(
      label(speed, speed_size, style::kInk, style::kInkDark, true)
        .font(font).content_align(Alignment::BottomCenter).flex(0),
      label("km/h", 42, style::kSecondary, style::kSecondaryDark, true)
        .content_align(Alignment::BottomCenter).flex(0)
    )
  ).take();
}

dsl::Create Vehicle::shortcut(const std::size_t index, const std::string_view name, const std::string_view title) {
  auto &active = active_[index];
  const auto caption = combine(active, desktop().dark, [](const bool selected, const bool dark) {
    return selected ? (dark ? 0xff9bceffu : 0xff104ea6u) : (dark ? 0xfff4f7ffu : 0xff171834u);
  });
  return tap([this, index, text = std::string(title)] {
#ifdef _WIN32
    if (index == 1) {
      source_.toggle_lamps();
      data_.set(source_.snapshot());
    } else {
      active_[index] = !active_[index].get();
    }
    const bool enabled = active_[index].get();
    desktop().command(text + (index == 3 ? (enabled ? "已折叠" : "已展开") : (enabled ? "已开启" : "已关闭")));
#else
    desktop().command("车控未接入，当前仅显示车辆状态");
#endif
  }, dsl::VBox(18).padding(Insets(0, 10, 0, 10))(
    dsl::Layers().fixed_size(102, 102).hcenter()(
      dsl::Border().radius(51).background(tone(0xc9ffffff, 0xff3e5068))(
        icon(name, 50, 0xff171834, 0xfff4f7ff).center()),
      dsl::Border().radius(51).background(0xff115fcc).visible(active)(icon(name, 50, 0xfffefefe, 0xfffefefe).center())
    ),
    label(title, 27).color(caption)
  )).take();
}

dsl::Create Vehicle::trip() {
  const auto column = [this](const std::string_view title, const std::string_view unit, auto member, const float weight) {
    const auto value = data_.map([member](const VehicleData &data) {
      const auto number = data.*member;
      if constexpr (std::integral<decltype(number)>) {
        if (number < 0) return std::string("--");
      } else if (member == &VehicleData::consumption ? number < -20.f : number < 0.f) return std::string("--");
      if constexpr (std::integral<decltype(number)>) return std::to_string(number);
      else return std::format("{:.1f}", number);
    });
    return dsl::VBox(6).width(0).flex(weight)(
      label(title, 24, 0xff475364, 0xffc6d1df).height(36).flex(0),
      dsl::HBox(10).hcenter().height(56).flex(0)(
        label(value, 42), label(unit, 22).margin(Insets(0, 14, 0, 0))
      )
    );
  };
  const auto separator = [] { return dsl::Border().background(tone(0x1f1c3047, 0x33dceaff)); };
  return dsl::VBox(44).width(1240).height(202).align(Alignment::BottomCenter).margin(Insets(42, 0, 42, 0))(
    separator().height(2).flex(0),
    dsl::HBox()(
      column("本次行驶", "km", &VehicleData::trip_km, 3), separator().fixed_size(2, 92),
      column("行驶时间", "min", &VehicleData::minutes, 3), separator().fixed_size(2, 92),
      column("平均电耗", "kWh/100km", &VehicleData::consumption, 4)
    )
  ).take();
}

} // namespace deepal
