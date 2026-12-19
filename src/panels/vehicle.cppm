export module deepal.vehicle;

import std;
import yuri.core;
import yuri.ui;
import yuri.graphics;
import deepal.controls;
import deepal.vehicle_data;
import deepal.bar_state;
import deepal.sr_host;

using namespace yuri::ui;
using layout::Alignment;
using layout::Insets;

export namespace deepal {

/**
 * 车辆 SR 画面在车辆面板内的区域，单位设计像素。
 * @param panel_width 面板宽度
 * @param panel_height 面板高度
 * @return 面板局部坐标，避开续航、门锁和快捷操作区
 */
yuri::graphics::Rect sr_frame(float panel_width, float panel_height);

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

  /**
   * 同步平台报告的 SR 状态。
   * @param state 最新状态
   */
  void set_sr(const SrState state) { sr_ = state; }

private:
  /** 续航、电池指示器与百分比。 */
  dsl::Create range_info();

  /** 门锁及其授权状态。 */
  dsl::Create lock_button();

  /**
   * 创建一项车辆快捷操作。
   * @param index 控制项序号
   * @param name 资源名
   * @param title 操作名
   */
  dsl::Create shortcut(std::size_t index, std::string_view name, std::string_view title);

  /** 行程信息和分隔线。 */
  dsl::Create trip();

  /** 没有渲染服务时的提示。 */
  dsl::Create sr_notice();

  VehicleSource &source_ = *yuri::injector->get_required_service<VehicleSource>(); // 平台车况
  Property<VehicleData> &data_ = desktop().vehicle;                               // 共享快照
  std::array<Property<bool>, 4> active_;                                          // 快捷项显示状态
  Property<SrState> sr_ {SrState::Connecting};                                    // 平台报告的 SR 状态
  Widget *mountains_ = nullptr;                                                   // 远景
  Widget *notice_ = nullptr;                                                      // SR 不可用提示
};

} // namespace deepal

namespace deepal {

constexpr float kWidePanel = 1100; // 面板达到此宽度切换宽布局
constexpr float kNarrowSr = 704;   // 窄面板的 SR 画面宽度
constexpr float kWideSr = 1280;    // 宽面板的 SR 画面宽度上限
constexpr float kSrBottom = 424;   // SR 画面底边距面板底部，让出快捷操作区

Vehicle::Vehicle(Widget *parent) : Widget(parent) {
  bind(data_, [this](const VehicleData &data) { active_[1] = data.lamps == 1; });
  dsl::mount_into(*this, dsl::VBox()(
    gradient(0xffcbdff5, 0xfff4faff, 0xff1d304a, 0xff537199).height(0).flex(34),
    gradient(0xfff4faff, 0xffc5d6e6, 0xff537199, 0xff394f68).height(0).flex(12),
    gradient(0xffc5d6e6, 0xfff1f6fd, 0xff394f68, 0xff222b38).height(0).flex(24),
    dsl::Border().background(tone(0xfff1f6fd, 0xff222b38)).height(0).flex(30)
  ));
  mountains_ = dsl::mount_into(*this, dsl::Image().image(image("mountains")).opacity(.34f));
  notice_ = dsl::mount_into(*this, sr_notice());
  dsl::mount_into(*this, dsl::Layers()(
    range_info(), lock_button(),
#ifdef __ANDROID__
    tap([] { bar_state().open(Sheet::Debug); }, dsl::Border().radius(48).background(style::surface())(
      label("查看车况", 32, style::kLink, style::kLinkDark, true)
    ), 48.f).fixed_size(328, 96).align(Alignment::BottomCenter).margin(Insets(0, 0, 0, 264)),
#else
    dsl::Grid(4).width(1240).height(180).align(Alignment::BottomCenter).margin(Insets(34, 0, 34, 247))(
      shortcut(0, "trunk", "后备箱"), shortcut(1, "lamps", "大灯"),
      shortcut(2, "window", "车窗"), shortcut(3, "mirror", "后视镜")
    ),
#endif
    trip()
  ));
}

void Vehicle::layout_children() {
  const bool wide = width() >= kWidePanel;
  children_.front()->apply_layout_geometry(local_bounds());
  mountains_->apply_layout_geometry(yuri::graphics::Rect::make_xywh(0, wide ? 52.f : 140.f, width(), wide ? 460.f : 315.f));
  notice_->apply_layout_geometry(sr_frame(width(), height()));
  children_.back()->apply_layout_geometry(local_bounds());
  Widget::layout_children();
}

dsl::Create Vehicle::range_info() {
  const auto range = data_.map([](const VehicleData &data) {
    return data.range_km < 0 ? std::string("--") : std::to_string(data.range_km);
  });
  const auto percent = data_.map([](const VehicleData &data) {
    return data.battery < 0 ? std::string("--") : std::format("{}%", data.battery);
  });
  const auto fraction = data_.map([](const VehicleData &data) { return std::clamp(data.battery, 0, 100) / 100.f; });
  return dsl::VBox(4).align(Alignment::TopLeft).margin(Insets(56, 58, 0, 0))(
    dsl::HBox(6).height(120)(
      label(range, 100).flex(0), label("km", 36).margin(Insets(0, 48, 0, 0)).flex(0)
    ),
    dsl::HBox(14).height(44).margin(Insets(6, 0, 0, 0))(
      dsl::HBox(2).fixed_size(67, 28).vcenter()(
        dsl::Border().background(tone(0xff171834, 0xfff4f7ff)).radius(7).padding(3).fixed_size(61, 28)(
          dsl::Border().background(tone(0xffdfebfa, 0xff384c68)).radius(4).padding(3)(
            dsl::ProgressBar().colors(0, 0xff12ad76).fill(tone(0xff12ad76, 0xff40e3a9)).progress(fraction)
          )
        ),
        dsl::Border().background(tone(0xff171834, 0xfff4f7ff)).radius(2).fixed_size(4, 12).vcenter()
      ),
      label(percent, 32).flex(0)
    )
  ).take();
}

dsl::Create Vehicle::lock_button() {
  const auto locked = data_.map([](const VehicleData &data) { return data.locked == 1; });
  const auto unknown = data_.map([](const VehicleData &data) { return data.locked < 0; });
#ifdef __ANDROID__
  const auto state = data_.map([](const VehicleData &data) {
    return std::string(data.locked < 0 ? "门锁未知" : data.locked ? "已上锁" : "未上锁");
  });
  return label(state, 26, style::kSecondary, style::kSecondaryDark).align(Alignment::TopRight)
    .margin(Insets(0, 84, 48, 0)).take();
#else
  return dsl::VBox().align(Alignment::TopRight).margin(Insets(0, 70, 50, 0))(
    tap([this] {
#ifdef _WIN32
      const bool closed = source_.toggle_lock();
      data_.set(source_.snapshot());
      desktop().command(closed ? "车辆已上锁" : "车辆已解锁");
#else
      desktop().command("当前仅支持查看门锁状态");
#endif
    }, dsl::Layers()(
      dsl::Border().radius(44).background(tone(0xc9ffffff, 0xff3e5068))(
        icon("unlock", 46, 0xff171834, 0xfff4f7ff).center()),
      dsl::Border().radius(44).background(0xff115fcc).visible(locked)(icon("lock", 46, 0xfffefefe, 0xfffefefe).center())
    ), 44.f).fixed_size(88, 88),
    label("状态未知", 18, 0xff475364, 0xffc6d1df).visible(unknown).height(40)
  ).take();
#endif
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

dsl::Create Vehicle::sr_notice() {
  const auto unavailable = sr_.map([](const SrState state) { return state == SrState::Missing || state == SrState::Failed; });
  return dsl::Layers()(
    dsl::Border().background(tone(0xb3ffffff, 0xb32a3140)).radius(36).padding(34, 12).center()(
      label("暂时无法显示行车环境", 26, 0xff475364, 0xffc6d1df)
    )
  ).visible(unavailable).take();
}

yuri::graphics::Rect sr_frame(const float panel_width, const float panel_height) {
  const bool wide = panel_width >= kWidePanel;
  // 宽面板两侧分别让出续航信息和门锁按钮，窄面板居中即可。
  const float width = wide ? std::min(kWideSr, panel_width - 450) : kNarrowSr;
  const float top = wide ? 150.f : 232.f;
  const float left = wide ? std::clamp(panel_width * .51f - width / 2, 260.f, panel_width - 190 - width)
                          : panel_width / 2 + 14 - width / 2;
  return yuri::graphics::Rect::make_xywh(left, top, width, std::max(0.f, panel_height - kSrBottom - top));
}

} // namespace deepal
