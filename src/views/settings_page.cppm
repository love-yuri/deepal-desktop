// 设置页沿用车辆卡片和右侧大窗的分栏，开合时从底栏图标中心铺展。

export module deepal.views.settings_page;

import std;
import yuri.ui;
import yuri.graphics;
import deepal.controls;
import deepal.app.scheduler;
import deepal.app.shell_state;
import deepal.services.appearance;
import deepal.services.settings;

using namespace yuri::ui;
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

/** 桌面设置页，常驻栏在页面外继续响应操作。 */
class SettingsPage final : public Widget {
public:
  /**
   * 订阅设置页开关，打开时再创建页面内容。
   * @param parent 主窗内容层
   */
  explicit SettingsPage(Widget *parent);

  /**
   * 按开合进度绘制水滴和页面内容。
   * @param canvas 目标画布
   */
  void render(Canvas *canvas) override;

  /** 过渡时仍需绘制下层分屏，但不能把触摸交给分屏应用。 */
  enum class Phase { Closed, Transition, Open };

  Property<Phase> phase { Phase::Closed }; // 供主窗同步分屏的可见性和交互状态

private:
  /** 目前可用的设置分类。 */
  enum class Category { Desktop, Notifications };

  /**
   * 创建分类按钮，选中状态与右侧显示的内容共用同一属性。
   * @param symbol 图标资源名
   * @param title 分类名称
   * @param category 目标分类
   * @return 分类按钮
   */
  dsl::Create menu_item(std::string_view symbol, std::string_view title, Category category);

  /**
   * 创建车辆插图、分类和固定在底部的退出按钮。
   * @return 左侧栏
   */
  dsl::Create sidebar();

  /** 在首次打开或内容已回收时挂载设置选项。 */
  void ensure_content();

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

  float transition_ = 0.f;                            // 打开进度，0 收起，1 完全展开
  bool shown_ = false;                                // 忽略首次绑定时回放的相同状态
  Property<Category> category_ { Category::Desktop }; // 当前分类
  Scheduler::Handle release_;                         // 短时间重开时复用选项和滚动位置
};

} // namespace deepal

namespace deepal {

constexpr float kSettingsSidebar = 744.f;                     // 对齐三屏布局的车辆卡片
constexpr Color kRowDay = 0xfff1f5fa, kRowNight = 0xff2e343e; // 设置项底色
constexpr Color kMarkNight = 0xff3580ee;                      // 夜间滑轨、单选和选中边框

/**
 * 创建带整块按压反馈的设置按钮。关闭系统动画后只改变底色。
 * @param click 点按动作
 * @param content 按钮内容
 * @param radius 可见圆角
 * @param fill 随主题和选择状态变化的底色
 * @return 保留系统点击音效的按钮
 */
dsl::ButtonNode settings_button(
  std::function<void()> click,
  dsl::Create content,
  const float radius,
  const Expression<Color> &fill = tone(0, 0)
) {
  const auto styles =
    combine(fill, appearance().reduce_motion, [radius](const Color color, const bool reduce) {
      auto result = touch_style();
      for (auto *state : { &result.normal, &result.hovered, &result.pressed, &result.disabled }) {
        state->radius = radius;
        state->scale_duration = reduce ? 0.f : 160.f;
      }
      result.normal.background = color;
      const bool dark = appearance().dark.get();
      const Color hover = dark ? 0x1ebec8deu : 0x1a516b8fu;
      result.hovered.background = color ? color : hover;
      result.pressed.background = dark ? 0xff35475fu : 0xffd7e8fcu;
      result.pressed.scale = reduce ? 1.f : .98f;
      return result;
    });
  return tap(std::move(click), std::move(content), radius).bind([styles](Widget &widget) {
    auto *const button = static_cast<components::Button *>(&widget);
    return styles.bind([button](const components::ButtonStyles &value) {
      button->set_style(value);
    });
  });
}

/**
 * 绘制随主题变色的轮廓，描边不参与布局测量。
 * @param radius 圆角半径
 * @param color 描边颜色
 * @return 透明底的描边层
 */
dsl::BorderNode settings_outline(const float radius, const Expression<Color> &color) {
  return dsl::Border().radius(radius).background(0u).bind([color](Widget &widget) {
    auto *const border = static_cast<components::Border *>(&widget);
    return color.bind([border](const Color ink) {
      border->set_border(ink, 4.f);
    });
  });
}

/**
 * 创建未接入分类，保留真实的不可用说明，不注册点击动作。
 * @param symbol 图标资源名
 * @param title 分类名称
 * @return 不可交互的菜单行
 */
dsl::Create unavailable_category(const std::string_view symbol, const std::string_view title) {
  return dsl::HBox(28)
    .height(112)
    .flex(0)
    .padding(Insets(36, 0))
    .enabled(false)(
      icon(symbol, 44, style::kSecondary, style::kSecondaryDark).vcenter(),
      label(title, style::kBody, style::kSecondary, style::kSecondaryDark)
        .content_align(Alignment::CenterLeft),
      label("暂不可用", style::kCaption, style::kSecondary, style::kSecondaryDark).flex(0)
    )
    .take();
}

/**
 * 根据实际桌面选择布局示意图，未知桌面不借用其他应用的画面。
 * @param package 系统枚举的桌面包名
 * @return 桌面布局或通用主页图标
 */
dsl::Create desktop_preview(const std::string_view package) {
  std::string_view artwork = "home-generic";
  if (package == "com.tinnove.launcher") {
    artwork = "home-factory";
  } else if (package == "yuri.deepal.desktop" || package == "dev.deepal.desktop") {
    artwork = "home-deepal";
  }
  return dsl::Image().image(image(artwork)).radius(18).height(368).flex(0).take();
}

/**
 * 创建默认桌面单选项。点击只提交请求，选中态完全由平台回读驱动。
 * @param entry 可选桌面
 * @return 可整块点按的选项
 */
dsl::Create desktop_choice(const DesktopEntry &entry) {
  const auto selected = settings().default_desktop == entry.package;
  const auto fill =
    combine(selected, appearance().dark, [](const bool on, const bool dark) -> Color {
      if (on) {
        return dark ? 0xff1b3a5d : 0xffe6f1ff;
      }
      return dark ? kRowNight : kRowDay;
    });
  const auto mark = tone(style::kPrimary, kMarkNight);
  auto radio = dsl::Layers().fixed_size(48, 48).vcenter()(
    settings_outline(24, tone(style::kSecondary, style::kSecondaryDark)).visible(!selected),
    dsl::Border().background(mark).radius(24).visible(selected)(
      dsl::Border().background(0xffffffff).fixed_size(18, 18).center().radius(9)
    )
  );
  auto content = dsl::Layers()(
    settings_outline(32, mark).visible(selected),
    dsl::VBox().padding(Insets(20, 20, 20, 0))(
      desktop_preview(entry.package),
      dsl::HBox(24).height(116).flex(0).padding(Insets(16, 0))(
        label(entry.label, style::kBody, style::kInk, style::kInkDark, true)
          .width(0)
          .flex(1)
          .content_align(Alignment::CenterLeft),
        label("当前默认", style::kCaption, style::kLink, style::kLinkDark, true)
          .flex(0)
          .visible(selected),
        std::move(radio)
      )
    )
  );
  return settings_button(
           [package = entry.package, selected] {
             if (!selected.get()) {
               settings().set_default_desktop(package);
             }
           },
           std::move(content).take(),
           32.f,
           fill
  )
    .height(504)
    .take();
}

/**
 * 创建与系统设置状态绑定的开关行。
 * @param state 当前开关状态
 * @param symbol 图标资源名
 * @param title 设置名称
 * @param summary 功能说明
 * @param change 设置服务的写入方法
 * @return 可整行点按的开关
 */
dsl::Create setting_row(
  Property<bool> &state,
  const std::string_view symbol,
  const std::string_view title,
  const std::string_view summary,
  void (SettingsService::*change)(bool)
) {
  const auto status = state.map([](const bool enabled) {
    return std::string(enabled ? "已开启" : "已关闭");
  });
  const auto ink = combine(state, appearance().dark, [](const bool enabled, const bool dark) {
    if (enabled) {
      return dark ? style::kLinkDark : style::kLink;
    }
    return dark ? style::kSecondaryDark : style::kSecondary;
  });
  const auto track =
    combine(state, appearance().dark, [](const bool enabled, const bool dark) -> Color {
      if (enabled) {
        return dark ? kMarkNight : style::kPrimary;
      }
      return dark ? 0xff73849c : 0xff697c95;
    });
  auto toggle = dsl::Border().fixed_size(112, 64).vcenter().background(track).radius(32).padding(6)(
    dsl::Layers()(
      dsl::Border()
        .background(0xffffffff)
        .radius(26)
        .fixed_size(52, 52)
        .align(Alignment::CenterLeft)
        .visible(!state),
      dsl::Border()
        .background(0xffffffff)
        .radius(26)
        .fixed_size(52, 52)
        .align(Alignment::CenterRight)
        .visible(state)
    )
  );
  auto content = dsl::HBox(32).padding(Insets(44, 0))(
    dsl::Border().fixed_size(96, 96).vcenter().radius(48).background(style::surface())(
      icon(symbol, 50, style::kLink, style::kLinkDark).center()
    ),
    dsl::VBox(10).flex(1).vcenter()(
      label(title, style::kBody, style::kInk, style::kInkDark, true)
        .height(42)
        .content_align(Alignment::CenterLeft),
      label(summary, style::kCaption, style::kSecondary, style::kSecondaryDark)
        .height(34)
        .content_align(Alignment::CenterLeft)
    ),
    label_colored(status, style::kCaption, ink, true).flex(0),
    std::move(toggle)
  );
  return settings_button(
           [&state, change] {
             (settings().*change)(!state.get());
           },
           std::move(content).take(),
           32.f,
           tone(kRowDay, kRowNight)
  )
    .height(200)
    .flex(0)
    .take();
}

/**
 * 按实际 HOME 应用生成选择区。过多时整个右侧内容可以滚动，标题与关闭按钮不动。
 * @return 默认桌面选择区和启动设置
 */
dsl::Create desktop_options() {
  const auto entries = settings().desktops();
  std::vector<dsl::Create> items;
  if (entries.empty()) {
    items.push_back(
      dsl::Border()
        .radius(32)
        .background(tone(kRowDay, kRowNight))
        .height(176)(
          label("没有可切换的桌面", style::kCaption, style::kSecondary, style::kSecondaryDark)
        )
        .take()
    );
  } else {
    std::vector<dsl::Create> choices;
    for (const auto &entry : entries) {
      choices.push_back(desktop_choice(entry));
    }
    items.push_back(dsl::Grid(2).spacing(32)(std::move(choices)).take());
    const auto note = settings().default_desktop.map([entries](const std::string &current) {
      return std::string(
        std::ranges::contains(entries, current, &DesktopEntry::package) ?
          "切换默认桌面后需重启车机生效" :
          "当前默认桌面不可用，切换默认桌面后需重启车机生效"
      );
    });
    items.push_back(
      dsl::HBox(14)
        .height(96)(
          icon("info", 32, style::kSecondary, style::kSecondaryDark).vcenter(),
          label(note, style::kCaption, style::kSecondary, style::kSecondaryDark)
            .content_align(Alignment::CenterLeft)
        )
        .take()
    );
  }
  items.push_back(label("启动选项", style::kTitle, style::kInk, style::kInkDark, true)
                    .height(72)
                    .margin(Insets(0, 48, 0, 28))
                    .content_align(Alignment::CenterLeft)
                    .take());
  items.push_back(setting_row(
    settings().boot_start,
    "startup",
    "开机自动启动",
    "车机启动后自动打开深蓝桌面",
    &SettingsService::set_boot_start
  ));
  return dsl::ScrollArea()(std::move(items)).take();
}

/**
 * 创建原厂提示和状态栏的开关列表。
 * @return 通知设置区
 */
dsl::Create notification_options() {
  return dsl::ScrollArea()
    .spacing(24)(
      setting_row(
        settings().guide_bar,
        "turn",
        "导航引导条",
        "在底栏上方显示原厂导航引导",
        &SettingsService::set_guide_bar
      ),
      setting_row(
        settings().system_bar,
        "signal",
        "系统状态栏",
        "在屏幕顶部显示原厂系统状态栏",
        &SettingsService::set_system_bar
      ),
      setting_row(
        settings().speed_overlay,
        "speed",
        "车速悬浮控件",
        "非 P 挡时显示原厂车速与告警悬浮条",
        &SettingsService::set_speed_overlay
      )
    )
    .take();
}

/**
 * 两端缓入缓出的平滑过渡。
 * @param value 线性进度
 * @return 平滑进度
 */
float page_smooth(const float value) {
  const float t = std::clamp(value, 0.f, 1.f);
  return t * t * (3.f - 2.f * t);
}

/**
 * 将总进度映射到指定区间。
 * @param start 区间起点
 * @param end 区间终点
 * @param progress 总进度
 * @return 区间内的平滑进度
 */
float page_range(const float start, const float end, const float progress) {
  return page_smooth((progress - start) / (end - start));
}

/**
 * 绘制滞后、收拢的水滴尾部，局部坐标的正 X 轴指向页面中心。
 * @param canvas 目标画布
 * @param offset 圆心相对启动图标的偏移
 * @param reach 尾迹长度
 * @param radius 圆滴半径
 * @param paint 页面底色画笔
 */
void draw_drop_tail(
  Canvas &canvas,
  const Point offset,
  const float reach,
  const float radius,
  const Paint &paint
) {
  if (reach <= radius) {
    return;
  }
  const float tip = std::min({ 18.f, radius * .5f, reach - radius });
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

dsl::Create SettingsPage::menu_item(
  const std::string_view symbol,
  const std::string_view title,
  const Category category
) {
  const auto selected = category_ == category;
  const auto fill =
    combine(selected, appearance().dark, [](const bool active, const bool dark) -> Color {
      if (!active) {
        return 0;
      }
      return dark ? 0xff35475f : style::kSurface;
    });
  const auto ink = combine(selected, appearance().dark, [](const bool active, const bool dark) {
    if (active) {
      return dark ? style::kLinkDark : style::kLink;
    }
    return dark ? style::kInkDark : style::kInk;
  });
  auto content = dsl::HBox(28).padding(Insets(36, 0))(
    dsl::Layers().fixed_size(44, 44).vcenter()(
      icon(symbol, 44, style::kLink, style::kLinkDark).visible(selected),
      icon(symbol, 44, style::kInk, style::kInkDark).visible(!selected)
    ),
    label_colored(title, style::kBody, ink, true).content_align(Alignment::CenterLeft),
    icon("right", 30, style::kLink, style::kLinkDark).vcenter().visible(selected)
  );
  return settings_button(
           [this, category] {
             category_ = category;
           },
           std::move(content).take(),
           28.f,
           fill
  )
    .height(112)
    .flex(0)
    .take();
}

dsl::Create SettingsPage::sidebar() {
  // 山景和车型只作插图，与车辆卡片共用资源，不在设置里重复实时读数。
  auto scenery = dsl::VBox().height(560).valignment(layout::VerticalAlignment::Top)(
    gradient(0xffcbdff5, 0xfff4faff, 0xff1d304a, 0xff537199).height(192).flex(0),
    gradient(0xfff4faff, 0xffc5d6e6, 0xff537199, 0xff394f68).height(64).flex(0),
    gradient(0xffc5d6e6, 0xfff1f6fd, 0xff394f68, 0xff222b38).height(304).flex(0)
  );
  auto exit = settings_button(
    [] {
      shell().request(ShellAction::ExitDesktop);
    },
    dsl::HBox(18)
      .center()(
        icon("power", 36, 0xffa61e33, 0xffff9aaa).vcenter(),
        label("退出桌面", style::kBody, 0xffa61e33, 0xffff9aaa, true)
      )
      .take(),
    28.f
  );
  return dsl::Border()
    .width(kSettingsSidebar)
    .min_width(kSettingsSidebar)
    .flex(0)
    .radius(kCardRadius)
    .clip_content()
    .background(tone(0xfff1f6fd, 0xff222b38))(dsl::Layers()(
      std::move(scenery),
      dsl::Image()
        .image(image("mountains"))
        .opacity(.34f)
        .fixed_size(kSettingsSidebar, 244)
        .align(Alignment::TopCenter)
        .margin(Insets(0, 68, 0, 0)),
      dsl::Image()
        .image(image("l06"))
        .fixed_size(620, 223)
        .align(Alignment::TopCenter)
        .margin(Insets(0, 170, 0, 0)),
      label("设置", style::kTitle, style::kInk, style::kInkDark, true)
        .height(88)
        .align(Alignment::TopLeft)
        .margin(Insets(64, 44, 0, 0)),
      dsl::VBox(12)
        .valignment(layout::VerticalAlignment::Top)
        .margin(Insets(44, 456, 44, 0))(
          menu_item("headUnit", "桌面设置", Category::Desktop),
          menu_item("bell", "通知设置", Category::Notifications),
          unavailable_category("display", "显示与界面"),
          unavailable_category("info", "关于桌面")
        ),
      std::move(exit)
        .height(96)
        .valignment(layout::VerticalAlignment::Bottom)
        .margin(Insets(44, 0, 44, 44))
    ))
    .take();
}

SettingsPage::SettingsPage(Widget *parent) : Widget(parent) {
  shown_ = shell().settings.get();
  transition_ = shown_ ? 1.f : 0.f;
  phase = shown_ ? Phase::Open : Phase::Closed;
  set_visible(shown_);
  if (shown_) {
    ensure_content();
  }
  bind(shell().settings, [this](const bool shown) {
    if (shown == shown_) {
      return;
    }
    shown_ = shown;
    if (shown) {
      ensure_content();
      set_visible(true);
    }
    // 开合动画只变换画面，不让尚未到位的按钮按最终位置接收点击。
    set_hit_test_mode(HitTestMode::SelfOnly);
    phase = Phase::Transition;
    animate_to(shown ? 1.f : 0.f);
  });
}

void SettingsPage::ensure_content() {
  release_.cancel();
  if (!children().empty()) {
    return;
  }
  const auto desktop = category_ == Category::Desktop;
  const auto heading = desktop.map([](const bool active) {
    return std::string(active ? "默认桌面" : "通知显示");
  });
  auto close = settings_button(
    [] {
      shell().settings = false;
    },
    icon("close", 44, style::kInk, style::kInkDark).center().take(),
    style::kHit * .5f
  );
  auto detail =
    dsl::Border()
      .radius(kCardRadius)
      .background(style::surface())
      .width(0)
      .flex(1)(dsl::Layers()(
        dsl::VBox(32).padding(Insets(64, 44, 64, 64))(
          label(heading, style::kTitle, style::kInk, style::kInkDark, true)
            .height(88)
            .flex(0)
            .content_align(Alignment::CenterLeft),
          dsl::Layers().height(0).flex(1)(
            dsl::Layers().visible(desktop)(desktop_options()),
            dsl::Layers().visible(!desktop)(notification_options())
          )
        ),
        std::move(close)
          .fixed_size(style::kHit, style::kHit)
          .align(Alignment::TopRight)
          .margin(Insets(0, 44, 44, 0))
      ));
  dsl::HBox(kPanelGap).padding(Insets(kOuterMargin, 0))(sidebar(), std::move(detail)).mount(this);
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
  if (transition_ >= 1.f && shown_) {
    phase = Phase::Open;
    set_hit_test_mode(HitTestMode::Normal);
  } else if (transition_ <= 0.f && !shown_) {
    set_visible(false);
    phase = Phase::Closed;
    // 等退出动画结束再释放，反向展开或快速重开时保留滚动位置。
    release_ = scheduler().after(std::chrono::seconds(3), [this] {
      while (!children().empty()) {
        remove_widget(children().back());
      }
    });
  }
  request_repaint();
}

void SettingsPage::render(Canvas *const canvas) {
  if (transition_ <= 0.f) {
    return;
  }
  if (transition_ >= 1.f) {
    // 展开后下层分屏已隐藏，直接沿用主窗背景，让卡片间隙和常驻栏连成一体。
    Widget::render(canvas);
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
    canvas->clip_rect(target);
    canvas->draw_image_rect(
      image(appearance().dark.get() ? "halo-dark" : "halo-light"),
      Rect::make_xywh(0, -kTopBarHeight, width_, height_ + kTopBarHeight + kDockHeight)
    );
    paint_subtree(canvas);
    canvas->restore();
  }
  canvas->restore();
}

} // namespace deepal
