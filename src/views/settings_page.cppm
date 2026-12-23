// 设置页：保留顶部状态栏，只显示桌面功能开关。
// 三个开关分别对应原厂导航引导条、系统状态栏和原厂车速悬浮控件。

export module deepal.views.settings_page;

import std;
import yuri.ui;
import yuri.graphics;
import deepal.controls;
import deepal.app.shell_state;
import deepal.services.appearance;
import deepal.services.settings;

using namespace yuri::ui;
using layout::Alignment;
using layout::Insets;

export namespace deepal {

/** 桌面设置页。 */
class SettingsPage final : public Widget {
public:
  /**
   * 挂载设置页内容和三个开关。
   * @param parent 主界面根节点
   */
  explicit SettingsPage(Widget *parent);

private:
  /**
   * 创建一行可点击开关。
   * @param state 当前开关状态
   * @param title 开关名称
   * @param summary 说明文字
   * @param change 传入新状态并应用
   */
  dsl::Create row(
    Property<bool> &state,
    std::string_view title,
    std::string_view summary,
    std::function<void(bool)> change
  );
};

} // namespace deepal

namespace deepal {

SettingsPage::SettingsPage(Widget *parent) : Widget(parent) {
  auto header = dsl::HBox(28).height(96).vcenter()(
    circle_button("left", [] { shell().settings = false; }).vcenter(),
    dsl::VBox(4).flex(1).vcenter()(
      label("设置", 48, style::kInk, style::kInkDark, true).height(60).content_align(Alignment::CenterLeft),
      label("桌面显示与系统界面", 26, style::kSecondary, style::kSecondaryDark)
        .height(36).content_align(Alignment::CenterLeft)
    )
  );
  const auto rule = [] {
    return dsl::Border().background(style::rule()).height(2).margin(Insets(24, 0, 24, 0));
  };
  auto card = dsl::Border().radius(style::kSheetRadius).background(style::surface()).padding(16, 12)(
    dsl::VBox(0)(
      row(
        settings().guide_bar,
        "导航引导条",
        "底栏上方的原厂导航引导条",
        [](const bool enabled) { settings().set_guide_bar(enabled); }
      ),
      rule(),
      row(
        settings().system_bar,
        "系统状态栏",
        "原厂顶部系统状态栏",
        [](const bool enabled) { settings().set_system_bar(enabled); }
      ),
      rule(),
      row(
        settings().speed_overlay,
        "原车车速悬浮控件",
        "非 P 挡时显示的原厂车速与告警悬浮条",
        [](const bool enabled) { settings().set_speed_overlay(enabled); }
      )
    )
  );
  dsl::Layers()(
    dsl::VBox(32).width(1480).align(Alignment::Center)(std::move(header), std::move(card))
  ).mount(this);
}

dsl::Create SettingsPage::row(
  Property<bool> &state,
  const std::string_view title,
  const std::string_view summary,
  std::function<void(bool)> change
) {
  const auto state_text = state.map([](const bool enabled) {
    return std::string(enabled ? "已开启" : "已关闭");
  });
  const auto state_ink = combine(state, appearance().dark, [](const bool enabled, const bool dark) {
    if (enabled) {
      return dark ? style::kLinkDark : style::kLink;
    }
    return dark ? style::kSecondaryDark : style::kSecondary;
  });
  const auto track = combine(state, appearance().dark, [](const bool enabled, const bool dark) {
    if (enabled) {
      return static_cast<yuri::graphics::Color>(dark ? 0xff3b82f6u : 0xff115fccu);
    }
    return static_cast<yuri::graphics::Color>(dark ? 0xff55657au : 0xff8a9ab0u);
  });
  auto switch_view = dsl::Layers().fixed_size(104, 56)(
    dsl::Border().background(track).radius(28),
    dsl::Border().background(tone(0xffffffff, 0xfff4f7ff)).radius(22).fixed_size(44, 44)
      .align(Alignment::CenterLeft).margin(Insets(6, 0, 0, 0)).visible(!state),
    dsl::Border().background(tone(0xffffffff, 0xfff4f7ff)).radius(22).fixed_size(44, 44)
      .align(Alignment::CenterRight).margin(Insets(0, 0, 6, 0)).visible(state)
  );
  return tap(
    [&state, change = std::move(change)] {
      change(!state.get());
    },
    dsl::HBox(32).height(136).padding(Insets(36, 0, 36, 0)).vcenter()(
      dsl::VBox(8).flex(1).vcenter()(
        label(title, 34, style::kInk, style::kInkDark, true).height(48).content_align(Alignment::CenterLeft),
        label(summary, 26, style::kSecondary, style::kSecondaryDark).height(36).content_align(Alignment::CenterLeft)
      ),
      dsl::HBox(24).flex(0).vcenter()(
        label_colored(state_text, 28, state_ink, true)
          .fixed_size(112, 44).vcenter().content_align(Alignment::CenterRight),
        std::move(switch_view)
      )
    ),
    32.f
  ).take();
}

} // namespace deepal
