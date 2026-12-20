module;
#ifdef __ANDROID__
#include <time.h>
#include <jni.h>
#endif

export module deepal.status;

import std;
import yuri.ui;
import yuri.graphics;
import deepal.controls;
import deepal.vehicle_data;
import deepal.bar_state;

using namespace yuri::ui;
using layout::Insets;

export namespace deepal {

/** Android 的网络和媒体回调状态。0 表示没有可显示的蜂窝网络制式或信号。 */
struct Connections {
  bool wifi = false, bluetooth = false;
  int generation = 0, bars = 0;
  int recording = -1; // 1 录制中，0 未录制，-1 未知
  bool operator==(const Connections &) const = default;
};

/** 时钟、车况和系统入口。 */
class StatusBar final : public Widget {
public:
  /**
   * 挂载状态栏并订阅车辆快照。
   * @param parent 座舱根节点
   */
  explicit StatusBar(Widget *parent);

  /** 更新本地时间，桌面预览固定为设计稿时间。 */
  void tick();

private:
  Property<Connections> links_;
  Property<std::string> time_ {"09:41"}; // 24 小时制
};

} // namespace deepal

namespace deepal {

#ifdef __ANDROID__
std::mutex links_mutex;
Connections links;

/** 在 Android 主线程发布，不跨线程更新控件。 */
extern "C" JNIEXPORT void JNICALL Java_dev_deepal_desktop_StatusSignals_publish(
    JNIEnv *, jobject, jboolean wifi, jboolean bluetooth, jint generation, jint bars, jint recording) {
  const std::lock_guard lock {links_mutex};
  links = {wifi != 0, bluetooth != 0, generation, bars, recording};
}

std::string local_time() {
  const auto now = std::time(nullptr);
  std::tm local {};
  if (!localtime_r(&now, &local)) return "--:--";
  return std::format("{:02}:{:02}", local.tm_hour, local.tm_min);
}
#endif

StatusBar::StatusBar(Widget *parent) : Widget(parent)
#ifdef __ANDROID__
  , time_(local_time())
#elif defined(_WIN32)
  , links_(Connections{true, true, 5, 4, 1}) // Windows 设计稿预览
#endif
{
  const auto outside = desktop().vehicle.map([](const VehicleData &data) {
    return data.outside ? std::format("{}°C", *data.outside) : std::string("--°C");
  });
  const auto range = desktop().vehicle.map([](const VehicleData &data) {
    return data.range_km < 0 ? std::string("--") : std::to_string(data.range_km);
  });
  const auto fraction = desktop().vehicle.map([](const VehicleData &data) {
    return std::clamp(data.battery, 0, 100) / 100.f;
  });
  // 选中挡位用专属语义色和胶囊底，未选中保持次文字色；不只用颜色区分状态。
  const auto gear_tone = [](const std::string_view name) -> std::pair<yuri::graphics::Color, yuri::graphics::Color> {
    if (name == "P") return {0xffa61e33u, 0xffff7187u}; // 驻车：红，日间 6.13:1 / 夜间 6.81:1
    if (name == "R") return {0xff8c4500u, 0xffffb454u}; // 倒车：琥珀，5.90:1 / 10.19:1
    if (name == "N") return {0xff104ea6u, 0xff9bceffu}; // 空挡：蓝，6.58:1 / 10.83:1
    if (name == "D") return {0xff005e3eu, 0xff56e5acu}; // 前进：绿，6.56:1 / 11.29:1
    return {style::kInk, style::kInkDark};
  };
  const auto gear = [this, &gear_tone](const std::string_view name) {
    const auto [day, night] = gear_tone(name);
    const auto selected = desktop().vehicle.map([name](const VehicleData &data) { return data.gear == name; });
    const auto ink = combine(desktop().vehicle, desktop().dark, [name, day, night](const VehicleData &data, const bool dark) {
      if (data.gear == name) return dark ? night : day;
      return dark ? style::kSecondaryDark : style::kSecondary;
    });
    const auto pill = combine(desktop().vehicle, desktop().dark, [name, day, night](const VehicleData &data, const bool dark) {
      if (data.gear != name) return yuri::graphics::Color(0);
      return yuri::graphics::with_alpha(dark ? night : day, dark ? 0x29 : 0x1f);
    });
    return dsl::Layers().fixed_size(50, 64).flex(0).vcenter()(
      dsl::Border().background(pill).radius(18).fixed_size(50, 56).center().visible(selected),
      label_colored(name, 36, ink, true).visible(selected),
      label(name, 28, style::kSecondary, style::kSecondaryDark).visible(!selected)
    );
  };
  const auto lamp = combine(desktop().vehicle, desktop().dark, [](const VehicleData &data, const bool dark) {
    const auto color = data.lamps == 1 ? (dark ? 0xff56e5acu : 0xff008463u) : (dark ? 0xffc6d1dfu : 0xff475364u);
    return image("icons/lamps", data.lamps < 0 ? color & 0x66ffffffu : color);
  });
  const auto symbol = [](std::string_view name) { return icon(name, 42, style::kInk, style::kInkDark).vcenter(); };
  // 右侧图标保持 88×88 触控区，可见底色只比 42×42 图标外扩 7（原型悬停、原生按下）。
  constexpr float kIconFeedbackRadius = 28.f;
  constexpr float kIconFeedbackInset = 16.f;
  auto range_status = dsl::VBox(4).min_width(144).flex(0).vcenter()(
    dsl::HBox(10).hcenter().height(40).flex(0)(
      icon("engine", 32, style::kSecondary, style::kSecondaryDark).vcenter(),
      dsl::HBox(6).flex(0)(
        label(range, style::kBody, style::kInk, style::kInkDark, true).font(desktop_font(style::kBody, true, true)),
        label("km", 24, style::kSecondary, style::kSecondaryDark).margin(Insets(0, 6, 0, 0))
      )
    ),
    dsl::Layers().height(5).flex(0)(
      dsl::Border().background(style::rule()).radius(2.5f),
      dsl::ProgressBar().colors(0, 0xff12ad76).fill(tone(0xff12ad76, 0xff40e3a9)).progress(fraction)
    )
  );
  const auto connection_opacity = [this](bool Connections::*field) {
    return links_.map([field](const Connections &value) { return value.*field ? 1.f : .42f; });
  };
  const auto network = links_.map([](const Connections &value) {
    return value.generation > 0 ? std::format("{}G", value.generation) : std::string("—");
  });
  // design/icons.js 的 signal 使用 24 单位视口，四根信号柱从 6 递增至 19。
  constexpr float unit = 40.f / 24.f;
  const auto bar = [this](int index, float height) {
    const auto fill = combine(links_, desktop().dark, [index](const Connections &value, bool dark) {
      const auto ink = dark ? style::kInkDark : style::kInk;
      return value.bars >= index ? ink : ink & 0x66ffffffu;
    });
    return dsl::Border().background(fill).fixed_size(4 * unit, height * unit).valignment(layout::VerticalAlignment::Bottom);
  };
  // 左侧是个人与车辆状态，右侧是记录仪、连接与时间天气；中间只留空白分组。
  auto clock = dsl::HBox(32).flex(0).vcenter()(
#ifdef __ANDROID__
    label(time_, 37.6f, style::kInk, style::kInkDark, true).font(desktop_font(37.6f, true, true)).fixed_size(120, 88).vcenter(),
#else
    tap([] { desktop().command("@theme"); }, label(time_, 37.6f, style::kInk, style::kInkDark, true)).fixed_size(120, 88).vcenter(),
#endif
    dsl::HBox(14).flex(0)(
#ifdef __ANDROID__
      label("车外", style::kCaption, style::kSecondary, style::kSecondaryDark),
#else
      icon("sun", 48).vcenter(),
#endif
      label(outside, 32).font(desktop_font(32, false, true)).min_width(70)
    )
  );
  dsl::HBox(36).padding(Insets(44, 0, 40, 0))(
    dsl::HBox(28).flex(0)(
      tap([] { bar_state().open(Sheet::Profile); }, icon("profile", 56).center()).fixed_size(88, 88).vcenter(),
      dsl::HBox(4).flex(0)(gear("P"), gear("R"), gear("N"), gear("D")),
      std::move(range_status),
      dsl::Image().source(lamp).fixed_size(48, 48).vcenter()
    ),
    dsl::VBox(),
    dsl::HBox(20).flex(0)(
      dsl::Image().source(combine(links_, desktop().dark, [](const Connections &value, bool dark) {
        if (value.recording == 1) return image(dark ? "icons/cameraDark" : "icons/camera");
        return image("icons/camera", dark ? style::kSecondaryDark : style::kSecondary);
      })).fixed_size(42, 42).vcenter(),
      dsl::HBox(9).flex(0)(
        label(network, 24, style::kInk, style::kInkDark, true).font(desktop_font(24, true, true)).min_width(30),
        dsl::HBox(2 * unit).fixed_size(40, 40).vcenter().padding(Insets(unit, 0, unit, 3 * unit))(
          bar(1, 6), bar(2, 10), bar(3, 14), bar(4, 19)
        )
      ),
      tap([] { bar_state().open(Sheet::Wifi); },
          symbol("wifi").opacity(connection_opacity(&Connections::wifi)).center(),
          kIconFeedbackRadius,
          kIconFeedbackInset)
        .fixed_size(88, 88).margin(Insets(-23, 0)).vcenter(),
      symbol("bluetooth").opacity(connection_opacity(&Connections::bluetooth)),
      tap([] { bar_state().open(Sheet::Notifications); },
          symbol("bell").center(),
          kIconFeedbackRadius,
          kIconFeedbackInset)
        .fixed_size(88, 88).margin(Insets(-23, 0)).vcenter(),
      dsl::Border().background(style::rule()).fixed_size(2, 36).vcenter(),
      std::move(clock)
    )
  ).mount(this);
}

void StatusBar::tick() {
#ifdef __ANDROID__
  time_ = local_time();
  Connections latest;
  {
    const std::lock_guard lock {links_mutex};
    latest = links;
  }
  if (links_.get() != latest) links_ = latest;
#endif
}

} // namespace deepal
