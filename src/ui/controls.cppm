module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.controls;

import std;
import yuri.core;
import yuri.graphics;
import yuri.ui;
import deepal.app.platform;
import deepal.services.appearance;

// 常量随控件模块一起再导出：每个视图都导入控件模块，直接使用设计尺寸、令牌和时长。
export import deepal.constants.layout;
export import deepal.constants.style;
export import deepal.constants.timing;

namespace dsl = yuri::ui::dsl;
using yuri::graphics::Color;
using yuri::graphics::ImagePtr;

export namespace deepal {

/**
 * 取得控件所在设计坐标到一个物理像素的比例。
 * @param widget 已挂载到窗口的控件
 */
float render_scale(const yuri::ui::Widget &widget);

/** 按系统触摸提示音设置播放一次点击音效；系统关闭提示音或静音系统流时由平台忽略。 */
void click_sound();

/**
 * 读取资源目录中的图片，白色表示保留原色。
 * @param name 不带扩展名的相对路径
 * @param tint 透明度蒙版的目标颜色
 * @param min_width 固定显示宽度，允许使用不小于该宽度的缩小层，0 保留原图
 * @return 当前使用者共享的图片，读取失败时为空
 */
ImagePtr image(std::string_view name, Color tint = 0xffffffffu, unsigned min_width = 0);

/**
 * 创建双色主题绑定。
 * @param day 日间颜色
 * @param night 夜间颜色
 */
auto tone(const Color day, const Color night) {
  return appearance().dark.map([day, night](const bool dark) {
    return dark ? night : day;
  });
}

/**
 * 已绑定主题和资源的图标。
 * @param name 图标名称
 * @param size 图标边长
 * @param day 日间着色
 * @param night 夜间着色
 */
dsl::ImageNode
icon(std::string_view name, float size, Color day = 0xffffffffu, Color night = 0xffffffffu);

/**
 * 创建随主题切换的渐变图片。
 * @param day_top 日间顶部颜色
 * @param day_bottom 日间底部颜色
 * @param night_top 夜间顶部颜色
 * @param night_bottom 夜间底部颜色
 */
dsl::ImageNode gradient(Color day_top, Color day_bottom, Color night_top, Color night_bottom);

/**
 * 选择跟随系统的中西文字体。
 * @param size 设计字号
 * @param bold 是否加粗
 * @param latin 是否只包含西文
 */
yuri::graphics::Font desktop_font(float size, bool bold, bool latin);

/**
 * 座舱标签样式，保留框架的文本属性绑定和布局测量。
 * @param text 文字或文字属性
 * @param size 字号
 * @param day 日间颜色
 * @param night 夜间颜色
 * @param bold 是否加粗
 */
template <typename Text>
auto label(
  const Text &text,
  const float size,
  const Color day = 0xff171834,
  const Color night = 0xfff4f7ff,
  const bool bold = false
) {
  const auto initial = [&] {
    if constexpr (yuri::ui::Observable<Text>) {
      return std::string(text.get());
    } else {
      return std::string(text);
    }
  }();
  const bool latin = !yuri::ui::Observable<Text> && !initial.empty()
                     && std::ranges::all_of(initial, [](const unsigned char value) {
                          return value < 128;
                        });
  const auto scaled = appearance().text_scale.map([size](const float scale) {
    // 车机固定宽度下优先放大较小的说明文字，留足 3 位数值和单位的空间。
    const float limit = size <= 28 ? 1.2f : size <= 34 ? 1.15f : size <= 44 ? 1.1f : 1.f;
    return size * std::clamp(scale, 1.f, limit);
  });
  return dsl::Label(text)
    .font(desktop_font(size, bold, latin))
    .size(scaled)
    .color(tone(day, night))
    .content_align(yuri::ui::layout::Alignment::Center);
}

/**
 * 语义色由调用方表达式提供的标签，适用于选中档位和状态反馈。
 * @param text 文字或文字属性
 * @param size 字号
 * @param color 颜色属性或表达式
 * @param bold 是否加粗
 */
template <typename Text, typename ColorSource>
  requires yuri::ui::Observable<ColorSource>
auto label_colored(
  const Text &text,
  const float size,
  const ColorSource &color,
  const bool bold = false
) {
  const auto initial = [&] {
    if constexpr (yuri::ui::Observable<Text>) {
      return std::string(text.get());
    } else {
      return std::string(text);
    }
  }();
  const bool latin = !yuri::ui::Observable<Text> && !initial.empty()
                     && std::ranges::all_of(initial, [](const unsigned char value) {
                          return value < 128;
                        });
  const auto scaled = appearance().text_scale.map([size](const float scale) {
    const float limit = size <= 28 ? 1.2f : size <= 34 ? 1.15f : size <= 44 ? 1.1f : 1.f;
    return size * std::clamp(scale, 1.f, limit);
  });
  return dsl::Label(text)
    .font(desktop_font(size, bold, latin))
    .size(scaled)
    .color(color)
    .content_align(yuri::ui::layout::Alignment::Center);
}

/** 随主题切换的表面、填充与分隔线颜色；固定令牌见 deepal.constants.style。 */
namespace style {

auto surface() {
  return tone(kSurface, kSurfaceDark);
}

auto fill() {
  return tone(0x1a516b8f, 0x1ebec8de);
}

auto rule() {
  return tone(0x1f1c3047, 0x33dceaff);
}

} // namespace style

/** 透明底、圆角触摸反馈的按钮样式。 */
const yuri::ui::components::ButtonStyles &touch_style();

/**
 * 使用框架按钮包装图标或复合内容。
 * @param click 点击动作
 * @param child 按钮内容
 * @param radius 触摸反馈圆角，需与内容可见圆角一致，避免反馈底色从圆角外露出
 * @param inset 可见反馈相对触控区的内缩，用于让触控区大于图标而不放大反馈底色
 */
template <dsl::Buildable Child>
auto tap(
  std::function<void()> click,
  Child &&child,
  const float radius = 32.f,
  const float inset = 0.f
) {
  auto styles = touch_style();
  for (auto *state : { &styles.normal, &styles.hovered, &styles.pressed, &styles.disabled }) {
    state->radius = radius;
    state->visual_inset = inset;
  }
  return dsl::Button("")
    .style(styles)
    .content(std::forward<Child>(child))
    .on_click([click = std::move(click)] {
      click_sound();
      if (click) {
        click();
      }
    });
}

/** 遮罩只接收关闭手势；不能套用普通按钮的按压缩放和底色，否则会闪出一圈窗口背景。 */
template <dsl::Buildable Child>
auto backdrop(std::function<void()> dismiss, Child &&mask) {
  const auto &plain = touch_style().normal;
  return dsl::Button("")
    .style({ .normal = plain, .hovered = plain, .pressed = plain, .disabled = plain })
    .content(std::forward<Child>(mask))
    .on_click(std::move(dismiss));
}

/** 车机空状态只保留一个明确入口，统一图标、标题和按钮层级。 */
inline auto panel_entry(
  std::string_view symbol,
  std::string_view title,
  std::string_view action,
  std::function<void()> run
) {
  using namespace style;
  return dsl::VBox(24).center()(
    icon(symbol, 132).radius(36).hcenter(),
    label(title, kTitle, kInk, kInkDark, true).height(68),
    tap(
      std::move(run),
      dsl::Border().radius(48).background(surface())(label(action, kBody, kLink, kLinkDark, true)),
      48.f
    )
      .fixed_size(328, 96)
      .hcenter()
  );
}

/** 圆形图标按钮：可见底片小于触控范围，用于浮层关闭和设置页返回。 */
inline auto circle_button(std::string_view symbol, std::function<void()> click) {
  return tap(
           std::move(click),
           dsl::Border().fixed_size(72, 72).center().radius(36).background(style::fill())(
             icon(symbol, 38, style::kInk, style::kInkDark).center()
           ),
           44.f
  )
    .fixed_size(style::kHit, style::kHit);
}

/** 统一浮层关闭按钮；可见圆片小于触摸范围。 */
inline auto close_button(std::function<void()> close) {
  return circle_button("close", std::move(close));
}

/**
 * 音乐及控制栏共用的滑杆样式。
 * @param progress 进度属性
 * @param changed 用户拖动回调
 */
template <yuri::ui::Observable Source>
auto slider(const Source &progress, std::function<void(float)> changed) {
  using yuri::ui::components::Slider;
  return dsl::Slider(progress, std::move(changed))
    .template property<&Slider::set_track>(tone(0x29171834, 0x38f4f7ff))
    .template property<&Slider::set_fill>(tone(0xff171834, 0xfff4f7ff))
    .configure([](Slider &control) {
      control.set_metrics(8, 22);
    });
}

} // namespace deepal

namespace deepal {

using namespace yuri::graphics;

float render_scale(const yuri::ui::Widget &widget) {
  const auto &host = widget.window();
  const auto origin = widget.map_from_ancestor(&host.content(), { 0.f, 0.f });
  const auto step = widget.map_from_ancestor(&host.content(), { 1.f, 0.f });
  const float design_per_logical = step.x - origin.x;
  // 车机逻辑坐标与物理像素 1:1；Windows 预览经父级 ViewBox
  // 映射为设计单位，再乘窗口内容缩放得到物理像素。
  return design_per_logical > 0.f ? host.scale() / design_per_logical : host.scale();
}

void click_sound() {
#ifdef __ANDROID__
  invoke_host("clickSound", "()Z", nullptr);
#endif
}

const yuri::ui::components::ButtonStyles &touch_style() {
  using namespace yuri::ui::components;
  static const auto styles = [] {
    ButtonStyle base;
    base.background = 0;
    base.border_width = 0;
    base.padding = {};
    base.radius = 32;
    base.scale_duration = 160;
    ButtonStyles result { base, base, base, base };
    result.pressed.scale = .93f;
    result.pressed.background = 0x303d81de;
    return result;
  }();
  return styles;
}

Font desktop_font(const float size, const bool bold, const bool latin) {
#ifdef _WIN32
  static const auto normal = font::load_from_file("C:/Windows/Fonts/msyh.ttc");
  static const auto heavy = font::load_from_file("C:/Windows/Fonts/msyhbd.ttc", true);
  static const auto number = font::load_from_file("C:/Windows/Fonts/arial.ttf");
  static const auto strong = font::load_from_file("C:/Windows/Fonts/arialbd.ttf", true);
#else
  static const auto normal = font::default_font().typeface();
  static const auto heavy = font::bold_font().typeface();
  static const auto number = font::load_from_file("/system/fonts/Roboto-Regular.ttf");
  static const auto strong = font::load_from_file("/system/fonts/Roboto-Bold.ttf", true);
#endif
  return Font(latin ? (bold ? strong : number) : (bold ? heavy : normal), size);
}

/**
 * 从资源目录读取一张原图。
 * @param path 不含扩展名的资源路径
 * @return 解码结果，文件不可用时为空
 */
ImagePtr read_image(const std::string_view path) {
  std::ifstream file(std::format("resources/{}.png", path), std::ios::binary | std::ios::ate);
  if (!file || file.tellg() <= 0) {
    return {};
  }
  std::string bytes(static_cast<std::size_t>(file.tellg()), '\0');
  if (!file.seekg(0).read(bytes.data(), static_cast<std::streamsize>(bytes.size()))) {
    return {};
  }
  return Image::from_encoded(bytes);
}

ImagePtr image(const std::string_view path, const Color tint, const unsigned min_width) {
  using Key = std::tuple<std::string, Color, unsigned>;
  // 控件和在途绘制命令决定寿命，让主题切换、面板关闭后不再使用的纹理也能回收。
  thread_local std::map<Key, std::weak_ptr<Image>> cache; // 仅索引仍有使用者的图片
  auto &cached = cache[{ std::string(path), tint, min_width }];
  if (auto current = cached.lock()) {
    return current;
  }
  if (min_width == 0 && tint == 0xffffffffu) {
    auto original = read_image(path);
    cached = original;
    return original;
  }
  const auto source = image(path);
  if (!source) {
    return {};
  }
  unsigned level = 0;
  auto size = static_cast<unsigned>(source->width());
  while (min_width > 0 && size / 2 >= min_width && level + 1 < source->level_count()) {
    size /= 2;
    ++level;
  }
  std::uint32_t width = 0, height = 0;
  const auto pixels = source->level(level, &width, &height);
  ImagePtr result = source;
  if (tint != 0xffffffffu) {
    std::vector<std::uint8_t> buffer(pixels.size());
    for (std::size_t offset = 0; offset < pixels.size(); offset += 4) {
      buffer[offset] = color_red(tint);
      buffer[offset + 1] = color_green(tint);
      buffer[offset + 2] = color_blue(tint);
      buffer[offset + 3] = static_cast<std::uint8_t>(pixels[offset + 3] * color_alpha(tint) / 255);
    }
    result = Image::from_rgba(width, height, buffer, false);
  } else if (level > 0) {
    // 原图已预乘透明度。只保留实际显示需要的层级，同时减少 CPU 像素和 GPU 纹理。
    result = Image::from_rgba(width, height, pixels);
  }
  cached = result;
  return result;
}

dsl::ImageNode
icon(const std::string_view name, const float size, const Color day, const Color night) {
  // 同一图标的常用尺寸共用 96 像素版本，大图标仍用完整资源。
  const unsigned min_width = size <= 96.f ? 96u : 0u;
  auto source =
    appearance().dark.map([key = std::string(name), day, night, min_width](const bool dark) {
      constexpr std::string_view kOriginal[] = { "music",    "performance", "mapApp", "musicApp",
                                                 "settings", "sun",         "camera", "profile" };
      const bool alternative = dark && key == "camera";
      const auto color = std::ranges::contains(kOriginal, key) ? 0xffffffffu : dark ? night : day;
      return image("icons/" + key + (alternative ? "Dark" : ""), color, min_width);
    });
  return dsl::Image().source(source).fixed_size(size, size);
}

dsl::ImageNode gradient(
  const Color day_top,
  const Color day_bottom,
  const Color night_top,
  const Color night_bottom
) {
  return dsl::Image().source(appearance().dark.map([=](const bool dark) {
    using yuri::ui::components::vertical_gradient;
    return dark ? vertical_gradient(night_top, night_bottom) :
                  vertical_gradient(day_top, day_bottom);
  }));
}

} // namespace deepal
