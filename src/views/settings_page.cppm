// 设置页与主窗共用底色，侧栏固定，右侧选项独立滚动。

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

  /** 系统返回时优先收起当前提示，没有提示时再关闭设置页。 */
  void back();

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
   * 创建桌面、通知分类和底部退出按钮。
   * @return 左侧栏
   */
  dsl::Create sidebar();

  /** 在首次打开或内容已回收时挂载设置选项。 */
  void ensure_content();

  /**
   * 收起当前展开的设置提示。
   * @return 本次是否收起了提示
   */
  bool dismiss_tooltip();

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
  std::array<Property<bool>, 5> tips_;                // 每个说明按钮各有一个弹出状态
  Scheduler::Handle release_;                         // 短时间重开时复用选项和滚动位置
};

} // namespace deepal

namespace deepal {

/** 指向设置项说明按钮的小三角。 */
class HintArrow final : public Widget {
public:
  using Widget::Widget;

  /**
   * 与气泡共用日夜底色。
   * @param canvas 目标画布
   */
  void paint(Canvas *canvas) override;
};

/** 勾选标记不依赖系统字体的符号覆盖范围。 */
class SettingsCheck final : public Widget {
public:
  using Widget::Widget;

  /**
   * 绘制分段按钮的选中标记。
   * @param canvas 目标画布
   */
  void paint(Canvas *canvas) override;
};

constexpr float kSettingsSidebar = 432.f;                       // 左侧栏目宽度
constexpr float kSegmentWidth = 400.f;                          // 常规分段的设计宽度
constexpr float kSettingsRow = 108.f;                           // 分类和每段选项的触控高度
constexpr float kSettingsRadius = 18.f;                         // 分类和分段按钮圆角
constexpr Color kSelectedFill = 0xff1054d8u;                    // 日间分段按钮选中底色
constexpr Color kSelectedDark = 0xff265ccbu;                    // 夜间分段按钮选中底色
constexpr Color kTipDay = 0xff26354au, kTipNight = 0xff394b64u; // 提示气泡底色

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
      const bool highlighted = color == kSelectedFill || color == kSelectedDark;
      result.pressed.background = highlighted ? 0xff0b3aa8u : dark ? 0xff34445cu : 0xffc8daf5u;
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
 * 生成单选分段。重复点按当前选项不发出写入请求。
 * @param title 可选值名称
 * @param selected 是否已由系统选中
 * @param choose 切换到此选项的动作
 * @return 单个分段按钮
 */
dsl::Create settings_choice(
  const std::string_view title,
  const Expression<bool> &selected,
  std::function<void()> choose
) {
  const auto fill = combine(selected, appearance().dark, [](const bool active, const bool dark) {
    return active ? (dark ? kSelectedDark : kSelectedFill) : 0u;
  });
  const auto ink = combine(selected, appearance().dark, [](const bool active, const bool dark) {
    return active ? 0xffffffffu : dark ? style::kInkDark : style::kInk;
  });
  auto content = dsl::Layers()(
    label_colored(title, 34, ink).margin(Insets(56, 0)),
    dsl::Component<SettingsCheck>()
      .fixed_size(32, 32)
      .align(Alignment::CenterRight)
      .margin(Insets(0, 0, 24, 0))
      .visible(selected)
  );
  return settings_button(
           [selected, choose = std::move(choose)] {
             if (!selected.get()) {
               choose();
             }
           },
           std::move(content).take(),
           kSettingsRadius,
           fill
  )
    .height(kSettingsRow)
    .take();
}

/**
 * 将说明锚定在标题旁的按钮上，触屏点击和鼠标点击共用相同的开合方式。
 * @param open 提示是否展开
 * @param summary 说明或不可用原因
 * @return 带提示气泡的说明按钮
 */
dsl::Create settings_tip(Property<bool> &open, const std::string_view summary) {
  auto bubble = dsl::HBox()(
    dsl::Component<HintArrow>().fixed_size(14, 28).vcenter(),
    dsl::Border()
      .radius(18)
      .background(tone(kTipDay, kTipNight))
      .padding(28, 12)(label(summary, 28, 0xffffffff, style::kInkDark).height(44))
  );
  // 返回键由设置页统一处理，避免框架和主窗一次各关闭一层。
  return settings_button(
           [&open] {
             open = !open.get();
           },
           icon("info", 38, style::kSecondary, style::kSecondaryDark).center().take(),
           style::kHit * .5f
  )
    .fixed_size(style::kHit, style::kHit)
    .flex(0)
    .popup(
      dsl::Popup(open)
        .placement(Placement::Right)
        .dismiss_on_outside_press()
        .dismiss_on_focus_lost()
        .content(std::move(bubble))
    )
    .take();
}

/**
 * 标题和互斥选项左对齐。桌面较多时改为单列，给较长的应用名留足宽度。
 * @param tip 说明按钮的弹出状态
 * @param title 设置名称
 * @param options 当前可用的选项
 * @param summary 说明或不可用原因
 * @return 可随列表一起滚动的设置项
 */
template <typename Text>
dsl::Create settings_group(
  Property<bool> &tip,
  const Text &title,
  std::vector<dsl::Create> options,
  const std::string_view summary
) {
  const int columns = options.size() > 3 ? 1 : static_cast<int>(options.size());
  // 开关固定为两段宽，三项及以上的桌面列表留出三段宽。
  const float track_width = kSegmentWidth * (options.size() > 2 ? 3.f : 2.f);
  auto choices =
    options.empty() ?
      label("暂无可用桌面", style::kBody, style::kSecondary, style::kSecondaryDark)
        .height(kSettingsRow)
        .take() :
      dsl::Grid(columns)(std::move(options)).take();
  return dsl::VBox(8)(
           dsl::HBox()
             .height(style::kHit)
             .flex(0)(label(title, 40).flex(0), settings_tip(tip, summary)),
           dsl::Border()
             .width(track_width)
             .halignment(layout::HorizontalAlignment::Left)
             .radius(kSettingsRadius)
             .background(tone(0xdfffffff, 0xff2b3340))(std::move(choices))
  )
    .take();
}

/**
 * 把布尔开关显示成明确的开、关两个目标，避免重复点击时反向切换。
 * @param tip 说明按钮的弹出状态
 * @param state 平台设置值
 * @param title 设置名称
 * @param summary 功能说明
 * @param change 设置服务的写入方法
 * @return 包含两个分段的设置项
 */
dsl::Create setting_row(
  Property<bool> &tip,
  const Property<bool> &state,
  const std::string_view title,
  const std::string_view summary,
  void (SettingsService::*change)(bool)
) {
  std::vector<dsl::Create> options;
  for (const bool enabled : { false, true }) {
    options.push_back(
      settings_choice(enabled ? "开启" : "关闭", state == enabled, [change, enabled] {
        (settings().*change)(enabled);
      })
    );
  }
  return settings_group(tip, title, std::move(options), summary);
}

/**
 * 只列出设备实际上报的 HOME 应用。系统无法确认默认桌面时不选中任何一项。
 * @param tip 桌面切换说明的弹出状态
 * @return 默认桌面选择区
 */
dsl::Create desktop_choices(Property<bool> &tip) {
  const auto entries = settings().desktops();
  std::vector<dsl::Create> options;
  for (const auto &entry : entries) {
    options.push_back(settings_choice(
      entry.label, settings().default_desktop == entry.package, [package = entry.package] {
        settings().set_default_desktop(package);
      }
    ));
  }
  // 未能读取当前桌面时，直接在标题中标明状态，避免用户必须打开说明才能发现。
  const auto title = settings().default_desktop.map([entries](const std::string &current) {
    const bool unknown =
      !entries.empty() && !std::ranges::contains(entries, current, &DesktopEntry::package);
    return std::string(unknown ? "默认桌面（当前状态不可用）" : "默认桌面");
  });
  return settings_group(
    tip,
    title,
    std::move(options),
    entries.empty() ? "未找到可设为默认桌面的应用" : "切换默认桌面后，重启车机生效"
  );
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

void HintArrow::paint(Canvas *const canvas) {
  Paint fill;
  fill.set_color(appearance().dark.get() ? kTipNight : kTipDay);
  PathBuilder arrow;
  arrow.move_to(width(), 0).line_to(0, height() * .5f).line_to(width(), height()).close();
  canvas->draw_path(arrow.detach(), fill);
}

void SettingsCheck::paint(Canvas *const canvas) {
  Paint stroke;
  stroke.set_color(0xffffffffu);
  stroke.set_stroke_width(4.f);
  stroke.set_stroke_cap(yuri::graphics::StrokeCap::Round);
  canvas->draw_line(3, 16, 12, 25, stroke);
  canvas->draw_line(12, 25, 29, 7, stroke);
}

dsl::Create SettingsPage::menu_item(
  const std::string_view symbol,
  const std::string_view title,
  const Category category
) {
  const auto selected = category_ == category;
  const auto fill = combine(selected, appearance().dark, [](const bool active, const bool dark) {
    return active ? (dark ? 0xff303b4cu : 0xffffffffu) : 0u;
  });
  auto content = dsl::Layers()(
    dsl::HBox(28).padding(Insets(36, 0))(
      icon(symbol, 42, style::kInk, style::kInkDark).vcenter(),
      label(title, 34).content_align(Alignment::CenterLeft)
    ),
    dsl::Border()
      .fixed_size(6, 42)
      .radius(3)
      .align(Alignment::CenterLeft)
      .background(tone(kSelectedFill, style::kLinkDark))
      .visible(selected)
  );
  return settings_button(
           [this, category] {
             category_ = category;
           },
           std::move(content).take(),
           kSettingsRadius,
           fill
  )
    .height(kSettingsRow)
    .flex(0)
    .take();
}

dsl::Create SettingsPage::sidebar() {
  auto exit = settings_button(
    [] {
      shell().request(ShellAction::ExitDesktop);
    },
    dsl::HBox(28)
      .padding(Insets(36, 0))(
        icon("power", 42, 0xffa61e33, 0xffff9aaa).vcenter(),
        label("退出桌面", 34, 0xffa61e33, 0xffff9aaa).content_align(Alignment::CenterLeft)
      )
      .take(),
    kSettingsRadius
  );
  return dsl::VBox(24)
    .width(kSettingsSidebar)
    .flex(0)
    .padding(Insets(0, 62, 0, 56))(
      label("设置", 60)
        .height(88)
        .flex(0)
        .margin(Insets(28, 0, 0, 0))
        .content_align(Alignment::CenterLeft),
      menu_item("headUnit", "桌面设置", Category::Desktop),
      menu_item("bell", "通知设置", Category::Notifications),
      dsl::VBox().height(0).flex(1),
      std::move(exit).height(kSettingsRow).flex(0)
    )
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
    } else {
      dismiss_tooltip();
    }
    // 开合动画只变换画面，不让尚未到位的按钮按最终位置接收点击。
    set_hit_test_mode(HitTestMode::SelfOnly);
    phase = Phase::Transition;
    animate_to(shown ? 1.f : 0.f);
  });
}

void SettingsPage::back() {
  if (!dismiss_tooltip()) {
    shell().settings = false;
  }
}

bool SettingsPage::dismiss_tooltip() {
  for (auto &tip : tips_) {
    if (tip.get()) {
      tip = false;
      return true;
    }
  }
  return false;
}

void SettingsPage::ensure_content() {
  release_.cancel();
  if (!children().empty()) {
    return;
  }
  const auto desktop = category_ == Category::Desktop;
  auto &[desktop_tip, boot_tip, guide_tip, system_tip, speed_tip] = tips_;
  auto close = settings_button(
    [] {
      shell().settings = false;
    },
    icon("close", 42, style::kInk, style::kInkDark).center().take(),
    style::kHit * .5f
  );
  auto detail = dsl::Layers().width(0).flex(1).margin(Insets(136, 0, 232, 0))(
    dsl::ScrollArea()
      .spacing(92)
      .padding(Insets(0, 78, 0, 48))
      .visible(desktop)(
        desktop_choices(desktop_tip),
        setting_row(
          boot_tip,
          settings().boot_start,
          "开机自动启动",
          "车机启动后自动打开深蓝桌面",
          &SettingsService::set_boot_start
        )
      ),
    dsl::ScrollArea()
      .spacing(92)
      .padding(Insets(0, 78, 0, 48))
      .visible(!desktop)(
        setting_row(
          guide_tip,
          settings().guide_bar,
          "导航引导条",
          "在底栏上方显示原厂导航引导",
          &SettingsService::set_guide_bar
        ),
        setting_row(
          system_tip,
          settings().system_bar,
          "系统状态栏",
          "在屏幕顶部显示原厂系统状态栏",
          &SettingsService::set_system_bar
        ),
        setting_row(
          speed_tip,
          settings().speed_overlay,
          "车速悬浮控件",
          "非 P 挡时显示原厂车速与告警，关闭前请挂入 P 挡",
          &SettingsService::set_speed_overlay
        )
      )
  );
  dsl::Layers()(
    dsl::HBox().padding(Insets(64, 0, 0, 0))(sidebar(), std::move(detail)),
    std::move(close)
      .fixed_size(style::kHit, style::kHit)
      .align(Alignment::TopRight)
      .margin(Insets(0, 40, 48, 0))
  )
    .mount(this);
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
    // 展开后下层分屏已隐藏，直接沿用主窗背景，让页面和常驻栏连成一体。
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
