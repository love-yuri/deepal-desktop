// 顶部状态栏。续航之后依次显示自动驻车、灯光、安全带告警、充放电和智驾。

module;
#ifdef __ANDROID__
#include <time.h>
#endif

export module deepal.views.status_bar;

import std;
import yuri.ui;
import yuri.graphics;
import deepal.controls;
import deepal.constants.timing;
import deepal.app.scheduler;
import deepal.app.shell_state;
import deepal.services.appearance;
import deepal.services.connectivity;
import deepal.vehicle_control.drive_assist;
import deepal.vehicle_control.vehicle_state;

using namespace yuri::ui;
using layout::Insets;

namespace deepal {

#ifdef __ANDROID__
/** 24 小时制的本地时间。 */
std::string local_time() {
  const auto now = std::time(nullptr);
  std::tm local {};
  if (!localtime_r(&now, &local)) {
    return "--:--";
  }
  return std::format("{:02}:{:02}", local.tm_hour, local.tm_min);
}
#endif

/** 智驾胶囊的文案、前景色与底色。 */
struct DriveBadgeStyle {
  std::string label;          // 显示文本
  yuri::graphics::Color ink;  // 文字与图标颜色
  yuri::graphics::Color pill; // 胶囊底色
};

} // namespace deepal

export namespace deepal {

/** 时钟、车况和系统入口。 */
class StatusBar final : public Widget {
public:
  /**
   * 挂载状态栏并绑定车辆与连接状态。
   * @param parent 主界面根节点
   */
  explicit StatusBar(Widget *parent);

private:
  enum class TurnLight { Off, Left, Right, Hazard };

  /** 合并左右两路仪表回调，分别控制灯位和亮灭。 */
  void update_turn();

  Property<TurnLight> turn_ { TurnLight::Off }; // 熄灭半周仍保留的灯位
  Property<bool> lit_ { false };                // 当前亮灭相位
  Property<std::string> time_ { "09:41" };      // 24 小时制
  Scheduler::Handle turn_task_;                 // 配对、闪烁、释放灯位三者互斥
  Scheduler::Handle clock_;                     // Android 上每秒刷新本地时间

#ifdef _WIN32
  /** 切换预览中的自动驻车、灯光、智驾、安全带和充放电。 */
  void preview_next();

  int preview_stage_ = 0;           // 当前演示组
  bool preview_lit_ = false;        // 模拟仪表闪烁的点亮半周
  Scheduler::Handle preview_blink_; // 模拟仪表状态码的周期跳变
#endif
};

} // namespace deepal

namespace deepal {

void StatusBar::update_turn() {
  const int left = vehicle().turn_left.get();
  const int right = vehicle().turn_right.get();
  turn_task_.cancel();
  if (left == 1 && right == 1) {
    turn_ = TurnLight::Hazard;
    lit_ = true;
    // 若车端持续报亮，仍要闪烁。收到任一侧熄灭时立即恢复跟随车端相位。
    turn_task_ = scheduler().every(kHazardPhase, [this] {
      lit_ = !lit_.get();
    });
    return;
  }
  lit_ = false;
  if (left == 1 || right == 1) {
    // 双闪的两侧不是同一条回调，稍等另一侧，避免每个边沿都闪过一帧绿色箭头。
    turn_task_ = scheduler().after(kTurnPairDelay, [this, left] {
      turn_ = left == 1 ? TurnLight::Left : TurnLight::Right;
      lit_ = true;
    });
  } else if (left < 0 || right < 0) {
    turn_ = TurnLight::Off;
  } else if (turn_.get() != TurnLight::Off) {
    turn_task_ = scheduler().after(kTurnLinger, [this] {
      turn_ = TurnLight::Off;
    });
  }
}

StatusBar::StatusBar(Widget *parent) :
  Widget(parent)
#ifdef __ANDROID__
  ,
  time_(local_time())
#endif
{
#ifdef __ANDROID__
  clock_ = scheduler().every(kClockTick, [this] {
    time_ = local_time();
  });
#endif
  const auto &car = vehicle();
  const auto &links = connectivity();
  const auto outside = car.outside.map([](const std::optional<int> &value) {
    return value ? std::format("{}°C", *value) : std::string("--°C");
  });
  const auto range = car.range_km.map([](const int kilometres) {
    return kilometres < 0 ? std::string("--") : std::to_string(kilometres);
  });
  const auto fraction = car.battery.map([](const int battery) {
    return std::clamp(battery, 0, 100) / 100.f;
  });
  // 选中挡位用专属语义色和胶囊底，未选中保持次文字色；不只用颜色区分状态。
  const auto gear_tone =
    [](const Gear gear) -> std::pair<yuri::graphics::Color, yuri::graphics::Color> {
    if (gear == Gear::Park) {
      return std::pair { 0xffa61e33u, 0xffff7187u }; // 驻车：红，日间 6.13:1 / 夜间 6.81:1
    }
    if (gear == Gear::Reverse) {
      return std::pair { 0xff8c4500u, 0xffffb454u }; // 倒车：琥珀，5.90:1 / 10.19:1
    }
    if (gear == Gear::Neutral) {
      return std::pair { 0xff104ea6u, 0xff9bceffu }; // 空挡：蓝，6.58:1 / 10.83:1
    }
    return std::pair { 0xff005e3eu, 0xff56e5acu }; // 前进：绿，6.56:1 / 11.29:1
  };
  const auto gear = [&gear_tone, &car](const Gear name) {
    const auto [day, night] = gear_tone(name);
    const auto selected = car.gear.map([name](const Gear value) {
      return value == name;
    });
    const auto ink =
      combine(car.gear, appearance().dark, [name, day, night](const Gear value, const bool dark) {
        if (value == name) {
          return dark ? night : day;
        }
        return dark ? style::kSecondaryDark : style::kSecondary;
      });
    const auto pill =
      combine(car.gear, appearance().dark, [name, day, night](const Gear value, const bool dark) {
        if (value != name) {
          return static_cast<yuri::graphics::Color>(0);
        }
        return yuri::graphics::with_alpha(dark ? night : day, dark ? 0x29 : 0x1f);
      });
    return dsl::Layers().fixed_size(50, 64).flex(0).vcenter()(
      dsl::Border().background(pill).radius(18).fixed_size(50, 56).center().visible(selected),
      label_colored(gear_label(name), 36, ink, true).visible(selected),
      label(gear_label(name), 28, style::kSecondary, style::kSecondaryDark).visible(!selected)
    );
  };
  const auto hold = combine(car.auto_hold, appearance().dark, [](const int state, const bool dark) {
    // 驻车时同时改用实心图标，待命和无读数都保留灰色轮廓。
    if (state == 1) {
      return image("icons/autoHoldActive", dark ? 0xff56e5acu : 0xff008463u, 96);
    }
    return image("icons/autoHold", dark ? style::kSecondaryDark : style::kSecondary, 96);
  });
  const auto drive_badge = combine(
    drive_assist().smart_mode,
    combine(
      drive_assist().smart_tone,
      appearance().dark,
      [](const int tone, const bool dark) {
        return std::pair { tone, dark };
      }
    ),
    [](const int mode, const std::pair<int, bool> &state) {
      const auto [tone, dark] = state;
      if (mode >= 1 && mode <= 3 && tone >= 1 && tone <= 2) {
        const auto ink =
          tone == 2 ? (dark ? 0xffffb454u : 0xff8c4500u) : (dark ? 0xff56e5acu : 0xff005e3eu);
        const auto label = mode == 1 ? std::string("ACC") :
                           mode == 2 ? std::string("IACC") :
                                       std::string("NCA");
        return DriveBadgeStyle { label, ink, yuri::graphics::with_alpha(ink, dark ? 0x29 : 0x1f) };
      }
      return DriveBadgeStyle {};
    }
  );
  const auto show_drive = drive_badge.map([](const DriveBadgeStyle &badge) {
    return !badge.label.empty();
  });
  const auto drive_label = drive_badge.map([](const DriveBadgeStyle &badge) {
    return badge.label;
  });
  const auto drive_ink = drive_badge.map([](const DriveBadgeStyle &badge) {
    return badge.ink;
  });
  const auto drive_pill = drive_badge.map([](const DriveBadgeStyle &badge) {
    return badge.pill;
  });
  const auto drive_icon = drive_badge.map([](const DriveBadgeStyle &badge) {
    return image("icons/driveAssist", badge.ink);
  });
  const auto symbol = [](const std::string_view name) {
    return icon(name, 42, style::kInk, style::kInkDark).vcenter();
  };
  bind(vehicle().turn_left, [this](const int) {
    update_turn();
  });
  bind(vehicle().turn_right, [this](const int) {
    update_turn();
  });
  constexpr auto kChargeDay = 0xff005939u;   // 日间充电提示色
  constexpr auto kChargeNight = 0xff56e5acu; // 夜间充电提示色
  const auto charge_fill = tone(
    yuri::graphics::with_alpha(kChargeDay, 0x18), yuri::graphics::with_alpha(kChargeNight, 0x22)
  );
  // 右侧图标保持 88×88 触控区，按下时底色比 42×42 图标向外扩展 7。
  constexpr float kIconFeedbackRadius = 28.f;
  constexpr float kIconFeedbackInset = 16.f;
  auto range_status = dsl::VBox(4).min_width(144).flex(0).vcenter()(
    dsl::HBox(10).hcenter().height(40).flex(0)(
      icon("engine", 32, style::kSecondary, style::kSecondaryDark).vcenter(),
      dsl::HBox(6).flex(0)(
        label(range, style::kBody, style::kInk, style::kInkDark, true)
          .font(desktop_font(style::kBody, true, true)),
        label("km", 24, style::kSecondary, style::kSecondaryDark).margin(Insets(0, 6, 0, 0))
      )
    ),
    dsl::Layers().height(5).flex(0)(
      dsl::Border().background(style::rule()).radius(2.5f),
      dsl::ProgressBar().colors(0, 0xff12ad76).fill(tone(0xff12ad76, 0xff40e3a9)).progress(fraction)
    )
  );
  const auto connection_opacity = [](const Property<bool> &link) {
    return link.map([](const bool on) {
      return on ? 1.f : .42f;
    });
  };
  const auto network = links.generation.map([](const int value) {
    return value > 0 ? std::format("{}G", value) : std::string("—");
  });
  // 信号图标使用 24 单位视口，四根信号柱从 6 递增至 19。
  constexpr float unit = 40.f / 24.f;
  const auto bar = [this, &links](const int index, const float height) {
    const auto fill =
      combine(links.bars, appearance().dark, [index](const int bars, const bool dark) {
        const auto ink = dark ? style::kInkDark : style::kInk;
        return bars >= index ? ink : ink & 0x66ffffffu;
      });
    return dsl::Border()
      .background(fill)
      .fixed_size(4 * unit, height * unit)
      .valignment(layout::VerticalAlignment::Bottom);
  };
  // 左侧是个人与车辆状态，右侧是记录仪、连接与时间天气；中间只留空白分组。
  auto clock = dsl::HBox(32).flex(0).vcenter()(
#ifdef __ANDROID__
    label(time_, 37.6f, style::kInk, style::kInkDark, true)
      .font(desktop_font(37.6f, true, true))
      .fixed_size(120, 88)
      .vcenter(),
#else
    tap(
      [] {
        appearance().toggle_theme();
      },
      label(time_, 37.6f, style::kInk, style::kInkDark, true)
    )
      .fixed_size(120, 88)
      .vcenter(),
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
  dsl::HBox(36)
    .padding(Insets(44, 0, 40, 0))(
      dsl::HBox(28).flex(0)(
        tap(
          [] {
            shell().open(Sheet::Profile);
          },
          icon("profile", 56).center()
        )
          .fixed_size(88, 88)
          .vcenter(),
        dsl::HBox(4)
          .flex(0)(gear(Gear::Park), gear(Gear::Reverse), gear(Gear::Neutral), gear(Gear::Drive))
          .margin(Insets(-16, 0, 0, 0)),
        tap(
          [] {
            shell().open(Sheet::Energy);
          },
          std::move(range_status),
          24.f
        )
          .min_width(144)
          .height(88)
          .flex(0)
          .vcenter(),
#ifdef _WIN32
        // Windows 预览的入口放在常驻图标上，关灯后仍能切换车况。
        tap(
          [this] {
            preview_next();
          },
          dsl::Image().source(hold).fixed_size(48, 48).center(),
          30.f,
          14.f
        )
          .fixed_size(88, 88)
          .margin(Insets(-20, 0))
          .vcenter(),
#else
        dsl::Image().source(hold).fixed_size(48, 48).vcenter(),
#endif
        icon("lamps", 48, 0xff008463u, 0xff56e5acu).vcenter().visible(car.lamps == 1),
        icon("highBeam", 48, style::kPrimary, style::kLinkDark)
          .vcenter()
          .visible(car.high_beam == 1),
        // 转向灯和双闪在熄灭半周保留位置，避免后续图标随之移动。
        dsl::Layers().fixed_size(48, 48).flex(0).vcenter().visible(turn_ != TurnLight::Off)(
          icon("turnLeft", 36, 0xff008463u, 0xff56e5acu)
            .center()
            .visible(lit_ && (turn_ == TurnLight::Left)),
          icon("turnRight", 36, 0xff008463u, 0xff56e5acu)
            .center()
            .visible(lit_ && (turn_ == TurnLight::Right)),
          dsl::Image()
            .image(image("icons/hazard"))
            .fixed_size(48, 48)
            .center()
            .visible(lit_ && (turn_ == TurnLight::Hazard))
        ),
        // 多个座位共用一枚告警图标，具体座位在车辆通知中查看。
        icon("seatBelt", 48, 0xffa3162cu, 0xffff8596u).vcenter().visible(car.belt_warnings > 0),
        icon("plug", 48, style::kLink, style::kLinkDark)
          .vcenter()
          .visible(car.power_flow == PowerFlow::Discharging),
        dsl::Border()
          .height(50)
          .flex(0)
          .radius(25)
          .padding(16, 0)
          .background(charge_fill)
          .vcenter()
          .visible(car.power_flow == PowerFlow::Charging)(dsl::HBox(8).center()(
            icon("bolt", 32, kChargeDay, kChargeNight).vcenter(),
            label(power_flow_label(PowerFlow::Charging), 24, kChargeDay, kChargeNight, true)
              .vcenter()
          )),
        dsl::Border()
          .fixed_size(132, 48)
          .radius(24)
          .background(drive_pill)
          .vcenter()
          .visible(show_drive)(dsl::HBox(8).center()(
            dsl::Image().source(drive_icon).fixed_size(30, 30).vcenter(),
            label_colored(drive_label, 24, drive_ink, true)
              .font(desktop_font(24, true, false))
              .vcenter()
          ))
      ),
      dsl::VBox(),
      dsl::HBox(20).flex(0)(
        dsl::Image()
          .source(combine(
            links.recording,
            appearance().dark,
            [](const int recording, const bool dark) {
              if (recording == 1) {
                return image(dark ? "icons/cameraDark" : "icons/camera");
              }
              return image("icons/camera", dark ? style::kSecondaryDark : style::kSecondary);
            }
          ))
          .fixed_size(42, 42)
          .vcenter(),
        dsl::HBox(9).flex(0)(
          label(network, 24, style::kInk, style::kInkDark, true)
            .font(desktop_font(24, true, true))
            .min_width(30),
          dsl::HBox(2 * unit).fixed_size(40, 40).vcenter().padding(Insets(unit, 0, unit, 3 * unit))(
            bar(1, 6), bar(2, 10), bar(3, 14), bar(4, 19)
          )
        ),
        tap(
          [] {
            shell().open(Sheet::Wifi);
          },
          symbol("wifi").opacity(connection_opacity(links.wifi)).center(),
          kIconFeedbackRadius,
          kIconFeedbackInset
        )
          .fixed_size(88, 88)
          .margin(Insets(-23, 0))
          .vcenter(),
        symbol("bluetooth").opacity(connection_opacity(links.bluetooth)),
        tap(
          [] {
            shell().open(Sheet::Notifications);
          },
          symbol("bell").center(),
          kIconFeedbackRadius,
          kIconFeedbackInset
        )
          .fixed_size(88, 88)
          .margin(Insets(-23, 0))
          .vcenter(),
        dsl::Border().background(style::rule()).fixed_size(2, 36).vcenter(),
        std::move(clock)
      )
    )
    .mount(this);
}

#ifdef _WIN32
void StatusBar::preview_next() {
  preview_stage_ = (preview_stage_ + 1) % 7;
  preview_blink_.cancel();
  preview_lit_ = false;
  vehicle().turn_left = 0;
  vehicle().turn_right = 0;
  // 左转、双闪分别与智驾和安全带提示并排，便于检查闪烁期间的布局。
  const bool assist = preview_stage_ >= 1 && preview_stage_ <= 3;
  const bool both = preview_stage_ == 4;
  vehicle().belt_warnings = both ? 1 : preview_stage_ == 5 ? 18 : 0;
  vehicle().set_power_light(PowerFlow::Charging, preview_stage_ == 5 ? 1 : 0);
  vehicle().set_power_light(PowerFlow::Discharging, preview_stage_ == 6 ? 1 : 0);
  drive_assist().smart_mode = assist ? 3 : 0;
  drive_assist().smart_tone = assist ? 1 : 0;
  drive_assist().cruise_kph = assist ? 75 : -1;
  vehicle().lamps = assist ? 1 : 0;
  vehicle().high_beam = preview_stage_ == 2 ? 1 : 0;
  vehicle().auto_hold = preview_stage_ == 3 ? 1 : 0;
  vehicle().gear = assist ? Gear::Drive : Gear::Park;
  vehicle().brake = preview_stage_ == 3 ? 1 : 0;
  vehicle().speed_kph = preview_stage_ == 1 || preview_stage_ == 2 ? 48 : 0;
  if (both) {
    vehicle().turn_left = 1;
    vehicle().turn_right = 1;
    return;
  }
  if (preview_stage_ != 2) {
    return;
  }
  // 模拟单侧仪表的原始亮灭回调。
  constexpr std::chrono::milliseconds kPreviewBlink { 360 };
  preview_blink_ = scheduler().every(kPreviewBlink, [this] {
    preview_lit_ = !preview_lit_;
    vehicle().turn_left = preview_lit_ ? 1 : 0;
  });
}
#endif

} // namespace deepal
