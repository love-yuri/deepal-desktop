// 设置页：与弹层共用水滴水滴展开和收拢动画，从底栏设置图标中心流出为页面。
// 分类菜单切换“桌面设置”（默认桌面与开机自启）和“通知设置”（现有三个桌面开关）。

export module deepal.views.settings_page;

import std;
import yuri.ui;
import yuri.graphics;
import deepal.controls;
import deepal.app.shell_state;
import deepal.services.appearance;
import deepal.services.settings;

using namespace yuri::ui;
using components::Border;
using layout::Alignment;
using layout::Insets;
using yuri::graphics::Canvas;
using yuri::graphics::Color;
using yuri::graphics::Paint;
using yuri::graphics::PathBuilder;
using yuri::graphics::Point;
using yuri::graphics::Rect;
using yuri::graphics::RRect;
using yuri::graphics::with_alpha_f;

export namespace deepal {

/** 桌面设置页。 */
class SettingsPage final : public Widget {
public:
  /** 挂载设置页内容和分类菜单。 */
  explicit SettingsPage(Widget *parent);

  /**
   * 按打开进度绘制水滴水滴、页面内容和收起状态。
   * @param canvas 目标画布
   */
  void render(Canvas *canvas) override;

  /** 页面完全展开并覆盖内容区时为真，主窗据此隐藏下层分屏。 */
  Property<bool> covering { false };

private:
  /** 设置页分类。 */
  enum class Category { Desktop, Notifications };

  /** 摆放左右两栏；页面内容自行裁切和过渡，不参与外层布局。 */
  void layout_children() override;

  /**
   * 创建左侧菜单行。
   * @param symbol 图标名称
   * @param title 分类标题
   * @param selected 是否选中
   * @param click 点击动作
   * @param enabled 是否可用
   */
  template <typename Selected>
  dsl::Create menu_item(std::string_view symbol, std::string_view title, const Selected &selected,
                        std::function<void()> click, bool enabled = true);

  /** 创建“桌面设置”页：默认桌面选择与开机自启。 */
  dsl::Create desktop_page();

  /** 创建“通知设置”页：现有三个桌面开关。 */
  dsl::Create notifications_page();

  /**
   * 创建默认桌面单选项。
   * @param title 桌面名称
   * @param package 目标桌面包名
   * @param summary 说明文字
   */
  dsl::Create desktop_choice(const std::string &title, const std::string &package,
                             const std::string &summary);

  /** 创建一行可点击开关。 */
  dsl::Create row(Property<bool> &state, std::string_view title, std::string_view summary,
                  std::function<void(bool)> change);

  /**
   * 启动向目标进度的过渡，中途切换从当前进度折返。
   * @param target 0 收起，1 展开
   */
  void animate_to(float target);

  /**
   * 写入页面过渡进度并同步下层分屏可见性。
   * @param progress 线性进度
   */
  void advance(float progress);

  /** 绘制页面底色。 */
  void paint_surface(Canvas *canvas) const;

  float transition_ = 0.f;    // 打开进度：0 收起，1 完全展开
  bool shown_ = false;        // 壳层设置页状态，用于忽略绑定首次回放
  Property<Category> category_ { Category::Desktop }; // 当前分类
  Border *sidebar_ = nullptr; // 左侧分类栏
  Border *detail_ = nullptr;  // 右侧配置区
  components::Button *close_button_ = nullptr; // 右上角关闭按钮
};

} // namespace deepal

namespace deepal {

static dsl::Create settings_divider() {
  return dsl::Border()
    .background(tone(0x1f1c3047, 0x33dceaff))
    .height(2)
    .flex(0)
    .margin(Insets(0, 16, 0, 16))
    .take();
}

static dsl::Create settings_group_label(std::string_view text) {
  return label(text, 24, style::kSecondary, style::kSecondaryDark, true)
    .height(34)
    .flex(0)
    .content_align(Alignment::CenterLeft)
    .take();
}

/** 默认桌面选项的说明文字，不暴露系统包名。 */
static std::string desktop_summary(const std::string_view package) {
  if (package == "dev.deepal.desktop") {
    return "使用深蓝 L06 车机桌面";
  }
  if (package == "com.tinnove.launcher") {
    return "切换回原厂车机桌面";
  }
  return "使用该应用作为默认桌面";
}

/** 右上角关闭按钮的四态样式：默认透明，悬停时显示圆形底片。 */
components::ButtonStyles settings_close_style(const bool dark) {
  using namespace components;
  ButtonStyle base;
  base.background = 0;
  base.border = 0;
  base.border_width = 0;
  base.padding = {};
  base.radius = style::kHit * .5f;
  base.scale_duration = 160;
  ButtonStyles styles { base, base, base, base };
  styles.hovered.background = dark ? 0x1ebec8de : 0x1a516b8f;
  styles.pressed.background = styles.hovered.background;
  styles.pressed.scale = .93f;
  return styles;
}

/** 平滑过渡曲线的两端缓入缓出。 */
float page_smooth(const float value) {
  const float t = std::clamp(value, 0.f, 1.f);
  return t * t * (3.f - 2.f * t);
}

/** 将总进度映射到指定区间的平滑进度。 */
float page_range(const float start, const float end, const float progress) {
  return page_smooth((progress - start) / (end - start));
}

/** 水滴头部向前移动，尾部滞后、收拢。局部坐标的正 X 轴指向页面中心。 */
void draw_drop_tail(
  Canvas &canvas,
  const Point offset,
  const float reach,
  const float radius,
  const Paint &paint
) {
  if (reach <= radius) return;
  const float tip = std::min({18.f, radius * .5f, reach - radius});
  const float neck = (reach + radius) * .5f;
  PathBuilder path;
  path.move_to(0.f, -radius)
    .cubic_to(-radius, -radius, -neck, -tip, -reach, -tip)
    .cubic_to(-reach - 1.33f * tip, -tip, -reach - 1.33f * tip, tip, -reach, tip)
    .cubic_to(-neck, tip, -radius, radius, 0.f, radius)
    .close();
  canvas.save();
  canvas.rotate(std::atan2(offset.y, offset.x) * 180.f / std::numbers::pi_v<float>);
  canvas.draw_path(path.detach(), paint);
  canvas.restore();
}

/** 单选圆点：选中为强调色实心圆加白色圆点，未选中为空心圆环。 */
template <typename Selected>
dsl::Create settings_radio(const Selected &selected) {
  const auto look = combine(selected, appearance().dark, [](const bool on, const bool dark) {
    return std::pair {
      on ? (dark ? 0xff3b82f6u : 0xff115fccu) : (dark ? 0xffc6d1dfu : 0xff475364u),
      on,
    };
  });
  return dsl::Layers().fixed_size(56, 56)(
    dsl::Border()
      .background(0x00000000u)
      .radius(28)
      .fixed_size(56, 56)
      .bind([look](Widget &widget) {
        auto *const mark = static_cast<components::Border *>(&widget);
        return look.bind([mark](const std::pair<Color, bool> &state) {
          const auto [color, on] = state;
          if (on) {
            mark->set_background(color);
            mark->set_border(color, 0.f);
          } else {
            mark->set_background(0x00000000u);
            mark->set_border(color, 4.f);
          }
        });
      }),
    dsl::Border()
      .background(tone(0xffffffff, 0xfff4f7ff))
      .radius(10)
      .fixed_size(20, 20)
      .center()
      .visible(selected)
  ).take();
}

template <typename Selected>
dsl::Create SettingsPage::menu_item(const std::string_view symbol, const std::string_view title,
                                    const Selected &selected, std::function<void()> click,
                                    const bool enabled) {
  const auto title_color = combine(selected, appearance().dark, [](const bool on, const bool dark) {
    if (on) {
      return dark ? style::kInkDark : style::kInk;
    }
    return dark ? style::kSecondaryDark : style::kSecondary;
  });
  const auto unselected = selected.map([](const bool on) { return !on; });
  const auto chevron_opacity = selected.map([](const bool on) { return on ? 1.f : .35f; });
  return tap(
    std::move(click),
    dsl::Layers().fixed_size(372, 76)(
      dsl::Border()
        .background(tone(0xffe6f1ff, 0xff1b3a5d))
        .radius(14)
        .visible(selected),
      dsl::HBox(16).padding(Insets(20, 0))(
        dsl::Layers().fixed_size(32, 32)(
          icon(symbol, 32, style::kLink, style::kLinkDark).visible(selected),
          icon(symbol, 32, style::kSecondary, style::kSecondaryDark).visible(unselected)
        ).vcenter(),
        label_colored(title, 30, title_color, true)
          .flex(1)
          .content_align(Alignment::CenterLeft),
        icon("right", 24, style::kSecondary, style::kSecondaryDark)
          .opacity(chevron_opacity)
          .vcenter()
      )
    ),
    20.f
  ).fixed_size(372, 76).flex(0).enabled(enabled).take();
}

SettingsPage::SettingsPage(Widget *parent) : Widget(parent) {
  const auto is_desktop = category_.map([](const Category value) {
    return value == Category::Desktop;
  });
  const auto is_notifications = category_.map([](const Category value) {
    return value == Category::Notifications;
  });
  const auto never = category_.map([](const Category) { return false; });

  auto sidebar =
    dsl::Border()
      .radius(18)
      .background(style::surface())
      .padding(24, 24)(dsl::VBox(14)(
        dsl::VBox(2).height(88).flex(0).vcenter()(
          label("设置", 44, style::kInk, style::kInkDark, true)
            .height(54)
            .content_align(Alignment::CenterLeft),
          label("深蓝 L06 车机桌面", 22, style::kSecondary, style::kSecondaryDark)
            .height(30)
            .content_align(Alignment::CenterLeft)
        ),
        settings_divider(),
        settings_group_label("系统"),
        menu_item(
          "home",
          "桌面设置",
          is_desktop,
          [this] {
            category_ = Category::Desktop;
          }
        ),
        menu_item(
          "bell",
          "通知设置",
          is_notifications,
          [this] {
            category_ = Category::Notifications;
          }
        ),
        menu_item(
          "settings", "显示与界面", never, [] {}, false
        ),
        settings_group_label("信息"),
        menu_item(
          "profile", "关于桌面", never, [] {}, false
        ),
        dsl::VBox().flex(1),
        tap(
          [] {
            shell().request(ShellAction::ExitDesktop);
          },
          dsl::Border().radius(14).background(style::fill())(
            label("退出桌面", style::kBody, 0xffa61e33, 0xffff9aaa, true)
          ),
          14.f
        )
          .fixed_size(372, style::kHit)
          .flex(0)
      ))
      .ref(sidebar_)
      .take();
  dsl::mount_into(*this, std::move(sidebar));

  auto close = dsl::Button("")
    .style(settings_close_style(appearance().dark.get()))
    .content(icon("close", 38, style::kInk, style::kInkDark).center())
    .on_click([] {
      click_sound();
      shell().settings = false;
    })
    .fixed_size(style::kHit, style::kHit)
    .align(Alignment::TopRight)
    .ref(close_button_)
    .take();

  auto detail = dsl::Border()
    .radius(18)
    .background(style::surface())
    .padding(24, 24)(
      dsl::Layers()(
        dsl::VBox(0).flex(1).visible(is_desktop)(desktop_page()),
        dsl::VBox(0).flex(1).visible(is_notifications)(notifications_page()),
        std::move(close)
      )
    )
    .ref(detail_)
    .take();
  dsl::mount_into(*this, std::move(detail));
  bind(appearance().dark, [this](const bool dark) {
    if (close_button_ != nullptr) {
      close_button_->set_style(settings_close_style(dark));
    }
  });

  const bool initial = shell().settings.get();
  shown_ = initial;
  transition_ = initial ? 1.f : 0.f;
  covering = initial;
  set_visible(initial);
  bind(shell().settings, [this](const bool shown) {
    if (shown == shown_) return;
    shown_ = shown;
    if (shown) {
      set_visible(true);
      covering = false;
      animate_to(1.f);
    } else {
      covering = false;
      animate_to(0.f);
    }
  });
}

dsl::Create SettingsPage::desktop_page() {
  const auto entries = settings().desktops();
  std::vector<dsl::Create> choices;
  choices.push_back(
    dsl::HBox(20).height(56).flex(0).padding(Insets(28, 0)).vcenter()(
      label("默认桌面", 26, style::kSecondary, style::kSecondaryDark, true)
        .content_align(Alignment::CenterLeft)
    ).take()
  );
  choices.push_back(settings_divider());
  if (entries.empty()) {
    choices.push_back(
      label("没有可切换的桌面", 26, style::kSecondary, style::kSecondaryDark)
        .height(128)
        .flex(0)
        .content_align(Alignment::CenterLeft)
        .margin(Insets(28, 0))
        .take()
    );
  } else {
    bool first = true;
    for (const auto &entry : entries) {
      if (!first) {
        choices.push_back(settings_divider());
      }
      first = false;
      choices.push_back(desktop_choice(entry.label, entry.package, desktop_summary(entry.package)));
    }
  }
  choices.push_back(
    label("切换默认桌面后需重启车机生效", 22, style::kSecondary, style::kSecondaryDark)
      .height(30)
      .flex(0)
      .content_align(Alignment::CenterLeft)
      .margin(Insets(28, 4, 28, 16))
      .take()
  );
  auto default_card = dsl::Border()
    .radius(18)
    .background(style::surface())
    .flex(0)
    .padding(18, 12)(dsl::VBox(0)(std::move(choices)));

  auto boot_card = dsl::Border()
    .radius(18)
    .background(style::surface())
    .flex(0)
    .padding(18, 12)(
      dsl::VBox(0)(
        dsl::HBox(20).height(56).flex(0).padding(Insets(28, 0)).vcenter()(
          label("自启", 26, style::kSecondary, style::kSecondaryDark, true)
            .content_align(Alignment::CenterLeft)
        ),
        settings_divider(),
        row(
          settings().boot_start,
          "开机自动启动",
          "车机启动后自动打开深蓝桌面",
          [](const bool enabled) { settings().set_boot_start(enabled); }
        )
      )
    );

  return dsl::VBox(12)(std::move(default_card), std::move(boot_card)).take();
}

dsl::Create SettingsPage::notifications_page() {
  auto settings_card = dsl::Border()
    .radius(18)
    .background(style::surface())
    .flex(0)
    .padding(18, 12)(
      dsl::VBox(0)(
        dsl::HBox(20).height(56).flex(0).padding(Insets(28, 0)).vcenter()(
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
  return dsl::VBox(0).flex(0)(std::move(settings_card)).take();
}

dsl::Create SettingsPage::desktop_choice(const std::string &title, const std::string &package,
                                         const std::string &summary) {
  const auto selected = settings().default_desktop.map(
    [package](const std::string &current) { return current == package; }
  );
  const auto state_text = selected.map([](const bool on) {
    return std::string(on ? "当前默认" : "");
  });
  return tap(
    [package, selected] {
      if (selected.get()) {
        return;
      }
      settings().set_default_desktop(package);
    },
    dsl::HBox(28).height(128).flex(0).padding(Insets(28, 0)).vcenter()(
      dsl::VBox(6).flex(1).vcenter()(
        label(title, 32, style::kInk, style::kInkDark, true)
          .height(44)
          .content_align(Alignment::CenterLeft),
        label(summary, 24, style::kSecondary, style::kSecondaryDark)
          .height(34)
          .content_align(Alignment::CenterLeft)
      ),
      dsl::HBox(20).flex(0).vcenter()(
        label(state_text, 26, style::kLink, style::kLinkDark, true)
          .fixed_size(128, 42)
          .vcenter()
          .content_align(Alignment::CenterRight),
        settings_radio(selected)
      )
    ),
    28.f
  ).take();
}

void SettingsPage::animate_to(const float target) {
  animation_manager->cancel(this);
  const float distance = std::abs(transition_ - target);
  const float duration = kModalDuration * distance;
  if (appearance().reduce_motion.get() || !attached_window() || duration <= 0.f) {
    advance(target);
    return;
  }
  start_animation<&SettingsPage::advance>(transition_, target, duration);
}

void SettingsPage::advance(const float progress) {
  transition_ = std::clamp(progress, 0.f, 1.f);
  const bool cover = transition_ >= 1.f && shown_;
  if (covering.get() != cover) {
    covering = cover;
  }
  if (transition_ <= 0.f && !shown_) {
    set_visible(false);
  }
  request_repaint();
}

void SettingsPage::layout_children() {
  constexpr float kPadding = 24.f;
  constexpr float kGap = 24.f;
  constexpr float kSidebarWidth = 420.f;
  const float inner_width = std::max(0.f, width_ - kPadding * 2.f);
  const float inner_height = std::max(0.f, height_ - kPadding * 2.f);
  const float sidebar_width = std::min(kSidebarWidth, inner_width);
  if (sidebar_ != nullptr) {
    sidebar_->apply_layout_geometry(Rect::make_xywh(kPadding, kPadding, sidebar_width, inner_height));
  }
  if (detail_ != nullptr) {
    const float detail_x = kPadding + sidebar_width + kGap;
    detail_->apply_layout_geometry(Rect::make_xywh(
      detail_x, kPadding, std::max(0.f, width_ - detail_x - kPadding), inner_height
    ));
  }
  Widget::layout_children();
}

void SettingsPage::paint_surface(Canvas *const canvas) const {
  Paint paint;
  paint.set_color(appearance().dark.get() ? 0xff121720u : 0xffe5ebf3u);
  canvas->draw_rect(local_bounds(), paint);
}

void SettingsPage::render(Canvas *const canvas) {
  if (transition_ <= 0.f) return;
  if (transition_ >= 1.f) {
    const int save = canvas->save();
    canvas->translate(x_, y_);
    paint_surface(canvas);
    if (sidebar_ != nullptr) sidebar_->render(canvas);
    if (detail_ != nullptr) detail_->render(canvas);
    canvas->restore_to_count(save);
    return;
  }

  const float progress = std::clamp(transition_, 0.f, 1.f);
  const Rect target = local_bounds();
  const Point target_center { target.center_x(), target.center_y() };
  const Point origin { width_ * .5f + kDockSettingsOffset, height_ + kDockHeight * .5f };
  const Point offset = (target_center - origin) * page_range(.05f, .92f, progress);
  const Point center = origin + offset;

  // 先从控件中心聚成圆滴，再铺展到页面实际尺寸，保持内容比例。
  const float drop =
    24.f * page_range(0.f, .12f, progress) + 56.f * page_range(.08f, .46f, progress);
  const float spread = page_range(.3f, 1.f, progress);
  const float w = std::lerp(2.f * drop, width_, spread);
  const float h = std::lerp(2.f * drop, height_, spread);
  const Rect body = Rect::make_xywh(-w * .5f, -h * .5f, w, h);
  const float radius = std::lerp(std::min(w, h) * .5f, 0.f, page_range(.4f, 1.f, progress));

  const Color page_color = appearance().dark.get() ? 0xff121720u : 0xffe5ebf3u;
  Paint paint;
  paint.set_color(page_color);

  canvas->save();
  canvas->translate(x_, y_);
  const float dim = page_range(0.f, .85f, progress);
  if (dim > .001f) {
    Paint mask;
    mask.set_color(with_alpha_f(0xff0b1829u, dim * (66.f / 255.f)));
    canvas->draw_rect(target, mask);
  }
  canvas->translate(center.x, center.y);
  const float reach = std::hypot(offset.x, offset.y) * (1.f - page_range(.18f, .58f, progress));
  draw_drop_tail(*canvas, offset, reach, drop, paint);
  canvas->draw_round_rect(body, radius, radius, paint);

  const float content = page_range(.52f, .86f, progress);
  if (content > 0.f) {
    canvas->clip_rrect(RRect::make_rect_xy(body, radius, radius));
    canvas->save_layer_alpha(content);
    // 内容与页面同步长大，剩下的圆滴半径给四周留白。
    canvas->scale(spread, spread);
    canvas->translate(-target_center.x, -target_center.y);
    if (sidebar_ != nullptr) sidebar_->render(canvas);
    if (detail_ != nullptr) detail_->render(canvas);
    canvas->restore();
  }
  canvas->restore();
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
    dsl::HBox(28).height(128).flex(0).padding(Insets(28, 0)).vcenter()(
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
