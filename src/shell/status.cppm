module;
#ifdef __ANDROID__
#include <time.h>
#include <jni.h>
#endif

export module deepal.status;

import std;
import yuri.ui;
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
    JNIEnv *, jobject, jboolean wifi, jboolean bluetooth, jint generation, jint bars) {
  const std::lock_guard lock {links_mutex};
  links = {wifi != 0, bluetooth != 0, generation, bars};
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
  , links_(Connections{true, true, 5, 4}) // Windows 设计稿预览
#endif
{
  const auto outside = desktop().vehicle.map([](const VehicleData &data) {
    return data.outside ? std::format("{}°C", *data.outside) : std::string("--°C");
  });
  const auto gear = [](const std::string_view name) {
    const auto selected = desktop().vehicle.map([name](const VehicleData &data) { return data.gear == name; });
    return dsl::Layers().width(22).flex(0)(
      label(name, 36, 0xff171834, 0xfff4f7ff, true).visible(selected),
      label(name, 28, 0xff475364, 0xffc6d1df).visible(!selected).margin(Insets(0, 6, 0, 0))
    );
  };
  const auto lamp = combine(desktop().vehicle, desktop().dark, [](const VehicleData &data, const bool dark) {
    const auto color = data.lamps == 1 ? (dark ? 0xff56e5acu : 0xff008463u) : (dark ? 0xffc6d1dfu : 0xff475364u);
    return image("icons/lamps", data.lamps < 0 ? color & 0x66ffffffu : color);
  });
  const auto symbol = [](std::string_view name) { return icon(name, 42, style::kInk, style::kInkDark).vcenter(); };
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
  // 系统数字字体的五字符时钟可能宽于稿件的 92 单位。留出字宽，不改变两侧中心线。
  dsl::HBox(36).padding(Insets(60, 0, 40, 0))(
#ifdef __ANDROID__
    label(time_, 37.6f, style::kInk, style::kInkDark, true).font(desktop_font(37.6f, true, true)).fixed_size(120, 88).margin(Insets(-14, 0)).vcenter(),
#else
    tap([] { desktop().command("@theme"); }, label(time_, 37.6f, style::kInk, style::kInkDark, true)).fixed_size(120, 88).margin(Insets(-14, 0)).vcenter(),
#endif
    dsl::HBox(14).flex(0)(icon("sun", 48).vcenter(), label(outside, 32).font(desktop_font(32, false, true)).min_width(70)),
    dsl::Border().background(style::rule()).fixed_size(2, 36).vcenter(),
    dsl::HBox(18).flex(0)(gear("P"), gear("R"), gear("N"), gear("D")),
    dsl::Image().source(lamp).fixed_size(48, 48).vcenter(),
    dsl::VBox(),
    dsl::HBox(32).flex(0)(
#ifdef __ANDROID__
      // 没有行车记录仪回报时保留图标位置，但不点亮原稿的红色录像指示灯。
      dsl::Image().source(desktop().dark.map([](bool dark) {
        return image("icons/camera", dark ? style::kSecondaryDark : style::kSecondary);
      })).fixed_size(42, 42).opacity(.66f).vcenter(),
#else
      symbol("camera"),
#endif
      symbol("bluetooth").opacity(connection_opacity(&Connections::bluetooth)),
      symbol("wifi").opacity(connection_opacity(&Connections::wifi)),
      dsl::HBox(9).flex(0)(
        label(network, 24, style::kInk, style::kInkDark, true).font(desktop_font(24, true, true)).min_width(30),
        dsl::HBox(2 * unit).fixed_size(40, 40).vcenter().padding(Insets(unit, 0, unit, 3 * unit))(
          bar(1, 6), bar(2, 10), bar(3, 14), bar(4, 19)
        )
      )
    ),
    // 增大通知和头像的命中区，但保持设计稿图标中心距。
    dsl::HBox().flex(0).margin(Insets(-13, 0, 0, 0))(
      tap([] { bar_state().open(Sheet::Notifications); }, symbol("bell").center()).fixed_size(86, 88).vcenter(),
      tap([] { bar_state().open(Sheet::Profile); }, icon("profile", 56).center()).fixed_size(86, 88).vcenter()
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
