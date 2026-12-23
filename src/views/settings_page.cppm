// 设置页：保留顶栏和底栏，在中间内容区提供车机风格的设置导航。
// 现有桌面开关集中在“通知设置”中，页面只展示当前真实可用的配置。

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
  /** 挂载设置页内容和分类菜单。 */
  explicit SettingsPage(Widget *parent);

private:
  /** 创建左侧菜单行。 */
  dsl::Create menu_item(std::string_view symbol, std::string_view title, bool selected,
                        bool enabled = true);

  /** 创建一行可点击开关。 */
  dsl::Create row(Property<bool> &state, std::string_view title, std::string_view summary,
                  std::function<void(bool)> change);
};

} // namespace deepal

namespace deepal {

static dsl::Create settings_divider() {
  return dsl::Border()
    .background(tone(0x1f1c3047, 0x33dceaff))
    .height(2)
    .margin(Insets(0, 16, 0, 16))
    .take();
}

static dsl::Create settings_group_label(std::string_view text) {
  return label(text, 24, style::kSecondary, style::kSecondaryDark, true)
    .height(34)
    .content_align(Alignment::CenterLeft)
    .take();
}

SettingsPage::SettingsPage(Widget *parent) : Widget(parent) {
  // 设置页是主窗口分层中的一整块内容，使用图层布局让浅色背景填满顶栏与底栏之间的区域。
  set_layout(new layout::LayersLayout());

  auto sidebar_note = dsl::Border()
    .radius(16)
    .background(tone(0xffeef5ff, 0xff1a3048))
    .padding(20, 18)(
      dsl::HBox(14).vcenter()(
        dsl::Border()
          .radius(14)
          .background(tone(0xffd7e8ff, 0xff214b78))
          .fixed_size(56, 56)(icon("settings", 30, style::kLink, style::kLinkDark).center()),
        dsl::VBox(4).flex(1).vcenter()(
          label("桌面设置", 28, style::kInk, style::kInkDark, true)
            .height(38)
            .content_align(Alignment::CenterLeft),
          label("设置会同步到车机系统", 22, style::kSecondary, style::kSecondaryDark)
            .height(30)
            .content_align(Alignment::CenterLeft)
        )
      )
    );

  auto sidebar = dsl::Border()
    .width(420)
    .radius(18)
    .background(style::surface())
    .padding(24, 24)(
      dsl::VBox(14)(
        dsl::HBox(18).height(88).vcenter()(
          circle_button("left", [] { shell().settings = false; }).vcenter(),
          dsl::VBox(2).flex(1).vcenter()(
            label("设置", 44, style::kInk, style::kInkDark, true)
              .height(54)
              .content_align(Alignment::CenterLeft),
            label("深蓝 L06 车机桌面", 22, style::kSecondary, style::kSecondaryDark)
              .height(30)
              .content_align(Alignment::CenterLeft)
          )
        ),
        settings_divider(),
        settings_group_label("系统"),
        menu_item("bell", "通知设置", true),
        menu_item("settings", "显示与界面", false, false),
        settings_group_label("信息"),
        menu_item("profile", "关于桌面", false, false),
        dsl::VBox().flex(1),
        std::move(sidebar_note)
      )
    );

  auto settings_card = dsl::Border()
    .radius(18)
    .background(style::surface())
    .padding(18, 12)(
      dsl::VBox(0)(
        dsl::HBox(20).height(56).padding(Insets(28, 0)).vcenter()(
          label("显示项", 26, style::kSecondary, style::kSecondaryDark, true)
            .content_align(Alignment::CenterLeft)
        ),
        settings_divider(),
        row(
          settings().guide_bar,
          "导航引导条",
          "显示底栏上方的原厂导航引导条",
          [](const bool enabled) { settings().set_guide_bar(enabled); }
        ),
        settings_divider(),
        row(
          settings().system_bar,
          "系统状态栏",
          "显示原厂顶部系统状态栏",
          [](const bool enabled) { settings().set_system_bar(enabled); }
        ),
        settings_divider(),
        row(
          settings().speed_overlay,
          "车速悬浮控件",
          "非 P 挡时显示原厂车速与告警悬浮条",
          [](const bool enabled) { settings().set_speed_overlay(enabled); }
        )
      )
    );

  auto page_header = dsl::HBox(20).height(104).vcenter()(
    dsl::Border()
      .radius(16)
      .background(tone(0xffdceaff, 0xff154887))
      .fixed_size(68, 68)(icon("bell", 34, style::kLink, style::kLinkDark).center()),
    dsl::VBox(4).flex(1).vcenter()(
      label("通知设置", 48, style::kInk, style::kInkDark, true)
        .height(58)
        .content_align(Alignment::CenterLeft),
      label("管理桌面与原厂界面的提示显示状态", 26, style::kSecondary, style::kSecondaryDark)
        .height(36)
        .content_align(Alignment::CenterLeft)
    )
  );

  auto content = dsl::Border()
    .background(tone(0xffe5ebf3, 0xff121720))
    .padding(24, 24)(
      dsl::HBox(24)(
        std::move(sidebar),
        dsl::VBox(20).flex(1)(std::move(page_header), std::move(settings_card))
      )
    );
  dsl::mount_into(*this, std::move(content).take());
}

dsl::Create SettingsPage::menu_item(const std::string_view symbol, const std::string_view title,
                                    const bool selected, const bool enabled) {
  const auto title_color = selected ? style::kInk : style::kSecondary;
  const auto title_dark = selected ? style::kInkDark : style::kSecondaryDark;
  const auto icon_color = selected ? style::kLink : style::kSecondary;
  const auto icon_dark = selected ? style::kLinkDark : style::kSecondaryDark;
  return tap(
    [] {},
    dsl::Layers().fixed_size(372, 76)(
      dsl::Border()
        .background(tone(0xffe6f1ff, 0xff1b3a5d))
        .radius(14)
        .visible(selected),
      dsl::HBox(16).padding(Insets(20, 0))(
        icon(symbol, 32, icon_color, icon_dark).vcenter(),
        label(title, 30, title_color, title_dark, selected)
          .flex(1)
          .content_align(Alignment::CenterLeft),
        icon("right", 24, style::kSecondary, style::kSecondaryDark)
          .opacity(selected ? 1.f : .35f)
          .vcenter()
      )
    ),
    20.f
  ).fixed_size(372, 76).enabled(enabled).take();
}

dsl::Create SettingsPage::row(Property<bool> &state, const std::string_view title,
                              const std::string_view summary, std::function<void(bool)> change) {
  const auto state_text = state.map([](const bool enabled) {
    return std::string(enabled ? "已开启" : "已关闭");
  });
  const auto state_ink = combine(state, appearance().dark, [](const bool enabled, const bool dark) {
    if (enabled) return dark ? style::kLinkDark : style::kLink;
    return dark ? style::kSecondaryDark : style::kSecondary;
  });
  const auto track = combine(state, appearance().dark, [](const bool enabled, const bool dark) {
    if (enabled) return static_cast<yuri::graphics::Color>(dark ? 0xff3b82f6u : 0xff115fccu);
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
    [&state, change = std::move(change)] { change(!state.get()); },
    dsl::HBox(28).height(128).padding(Insets(28, 0)).vcenter()(
      dsl::VBox(6).flex(1).vcenter()(
        label(title, 32, style::kInk, style::kInkDark, true)
          .height(44)
          .content_align(Alignment::CenterLeft),
        label(summary, 24, style::kSecondary, style::kSecondaryDark)
          .height(34)
          .content_align(Alignment::CenterLeft)
      ),
      dsl::HBox(20).flex(0).vcenter()(
        label_colored(state_text, 26, state_ink, true)
          .fixed_size(112, 42)
          .vcenter()
          .content_align(Alignment::CenterRight),
        std::move(switch_view)
      )
    ),
    28.f
  ).take();
}

} // namespace deepal
