export module deepal.controls;

import std;
import yuri.core;
import yuri.graphics;
import yuri.ui;
import deepal.vehicle_data;

namespace dsl = yuri::ui::dsl;
using yuri::graphics::Color;
using yuri::graphics::ImagePtr;

export namespace deepal {

/** UI 线程共享状态，生命周期由应用注入容器管理。 */
struct DesktopState {
  yuri::ui::Property<bool> dark {false};    // 当前主题
  yuri::ui::Property<VehicleData> vehicle;  // 平台快照
  yuri::ui::Property<bool> modal {false};   // 控制栏弹层状态
  std::function<void(std::string)> command; // 桌面动作和短提示
};

/** 取得当前应用的座舱状态。 */
DesktopState &desktop();

/**
 * 读取资源目录中的图片，白色表示保留原色。
 * @param name 不带扩展名的相对路径
 * @param tint 透明度蒙版的目标颜色
 */
ImagePtr image(std::string_view name, Color tint = 0xffffffffu);

/**
 * 创建双色主题绑定。
 * @param day 日间颜色
 * @param night 夜间颜色
 */
auto tone(const Color day, const Color night) {
  return desktop().dark.map([day, night](const bool dark) { return dark ? night : day; });
}

/**
 * 已绑定主题和资源的图标。
 * @param name 图标名称
 * @param size 图标边长
 * @param day 日间着色
 * @param night 夜间着色
 */
dsl::ImageNode icon(std::string_view name, float size, Color day = 0xffffffffu, Color night = 0xffffffffu);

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
auto label(const Text &text, const float size, const Color day = 0xff171834, const Color night = 0xfff4f7ff, const bool bold = false) {
  const auto initial = [&] {
    if constexpr (yuri::ui::Observable<Text>) return std::string(text.get());
    else return std::string(text);
  }();
  const bool latin = !initial.empty() && std::ranges::all_of(initial, [](const unsigned char value) { return value < 128; });
  return dsl::Label(text).font(desktop_font(size, bold, latin)).color(tone(day, night)).content_align(yuri::ui::layout::Alignment::Center);
}

/** 透明底、圆角触摸反馈的按钮样式。 */
const yuri::ui::components::ButtonStyles &touch_style();

/**
 * 使用框架按钮包装图标或复合内容。
 * @param click 点击动作
 * @param child 按钮内容
 */
template <dsl::Buildable Child>
auto tap(std::function<void()> click, Child &&child) {
  return dsl::Button("").style(touch_style()).content(std::forward<Child>(child)).on_click(std::move(click));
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
    .configure([](Slider &control) { control.set_metrics(8, 22); });
}

} // namespace deepal

namespace deepal {

using namespace yuri::graphics;

DesktopState &desktop() {
  return *yuri::injector->get_required_service<DesktopState>();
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
    ButtonStyles result {base, base, base, base};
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

ImagePtr image(const std::string_view path, const Color tint) {
  static thread_local std::map<std::pair<std::string, Color>, ImagePtr> cache; // 解码和着色结果
  auto [entry, inserted] = cache.try_emplace(std::make_pair(std::string(path), tint));
  auto &result = entry->second;
  if (!inserted) return result;
  if (tint == 0xffffffffu) {
    std::ifstream file(std::format("resources/{}.png", path), std::ios::binary | std::ios::ate);
    if (file && file.tellg() > 0) {
      std::string bytes(static_cast<std::size_t>(file.tellg()), '\0');
      if (file.seekg(0).read(bytes.data(), static_cast<std::streamsize>(bytes.size()))) result = Image::from_encoded(bytes);
    }
    return result;
  }
  const auto &source = image(path);
  if (!source) return result;
  const auto pixels = source->pixels();
  std::vector<std::uint8_t> buffer(pixels.size());
  for (std::size_t offset = 0; offset < pixels.size(); offset += 4) {
    buffer[offset] = color_red(tint);
    buffer[offset + 1] = color_green(tint);
    buffer[offset + 2] = color_blue(tint);
    buffer[offset + 3] = static_cast<std::uint8_t>(pixels[offset + 3] * color_alpha(tint) / 255);
  }
  result = Image::from_rgba(source->width(), source->height(), buffer, false);
  return result;
}

dsl::ImageNode icon(const std::string_view name, const float size, const Color day, const Color night) {
  auto source = desktop().dark.map([key = std::string(name), day, night](const bool dark) {
    constexpr std::string_view kOriginal[] = {"music", "carApp", "mapApp", "musicApp", "phoneApp", "sun", "camera", "profile", "compass"};
    const bool alternative = dark && (key == "camera" || key == "compass");
    const auto color = std::ranges::contains(kOriginal, key) ? 0xffffffffu : dark ? night : day;
    return image("icons/" + key + (alternative ? "Dark" : ""), color);
  });
  return dsl::Image().source(source).fixed_size(size, size);
}

dsl::ImageNode gradient(const Color day_top, const Color day_bottom, const Color night_top, const Color night_bottom) {
  return dsl::Image().source(desktop().dark.map([=](const bool dark) {
    using yuri::ui::components::vertical_gradient;
    return dark ? vertical_gradient(night_top, night_bottom) : vertical_gradient(day_top, day_bottom);
  }));
}

} // namespace deepal
