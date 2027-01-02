export module deepal.tests.status_bar;

import std;
import yuri.ui;
import yuri.graphics;
import deepal.app.shell_state;
import deepal.constants.layout;
import deepal.constants.timing;
import deepal.services.appearance;
import deepal.vehicle_control.drive_assist;
import deepal.vehicle_control.vehicle_state;
import deepal.views.sheets;
import deepal.views.status_bar;

namespace ui = yuri::ui;
using namespace std::chrono_literals;

namespace deepal::tests {

/**
 * 检查状态变化只占一枚图标的宽度，避免出现额外文字或挤动其他提示。
 * @param on 显示图标时的顶栏
 * @param off 隐藏图标时的顶栏
 * @param hazard 是否额外检查双闪的黄色
 * @return 是否只改变了一个图标
 */
bool has_single_icon(
  const yuri::graphics::Image &on,
  const yuri::graphics::Image &off,
  const bool hazard = false
) {
  const auto lit = on.pixels();
  const auto dark = off.pixels();
  int pixels = 0;
  int first = on.width();
  int last = 0;
  for (std::size_t i = 0; i < lit.size(); i += 4) {
    if (lit[i] == dark[i] && lit[i + 1] == dark[i + 1] && lit[i + 2] == dark[i + 2]) {
      continue;
    }
    const int x = static_cast<int>((i / 4) % on.width());
    first = std::min(first, x);
    last = std::max(last, x);
    if (!hazard || (lit[i] > 230 && lit[i + 1] > 170 && lit[i + 2] < 80)) {
      ++pixels;
    }
  }
  return pixels > 200 && last - first < 48;
}

} // namespace deepal::tests

export namespace deepal::tests {

/**
 * 离屏检查顶栏在持续点亮、逐路跳变、断连和系统大字号下的显示。
 * @param directory 验收截图目录
 * @return 成功为零
 * @throws std::runtime_error 截图生成失败
 */
int check_status(const std::filesystem::path &directory) {
  std::filesystem::create_directories(directory);
  auto &car = vehicle();
  auto root = std::make_unique<ui::Widget>(nullptr);
  ui::dsl::Layers()(
    ui::dsl::Component<StatusBar>()
      .height(kTopBarHeight)
      .valignment(ui::layout::VerticalAlignment::Top),
    ui::dsl::Component<ControlSheets>().center().visible(shell().modal)
  )
    .mount(root.get());
  ui::WindowBase host(std::move(root));
  host.on_focus_changed(true);
  const auto tap = [&host](const float x, const float y) {
    host.on_pointer_enter(x, y);
    host.on_pointer_button(ui::MouseButton::Left, true, x, y);
    host.on_pointer_button(ui::MouseButton::Left, false, x, y);
    host.on_pointer_leave();
  };
  const auto dismiss = shell().actions.connect([](const ShellAction action) {
    if (action == ShellAction::Dismiss) {
      shell().modal = false;
    }
  });
  const auto wait = [](const std::chrono::milliseconds delay) {
    std::this_thread::sleep_for(delay + 50ms);
    ui::dispatcher.process_pending();
  };
  for (const bool dark : { false, true }) {
    appearance().dark = dark;
    appearance().text_scale = dark ? 1.4f : 1.f;
    appearance().reduce_motion = dark;
    host.on_resize(kDesignWidth, kTopBarHeight);
    const auto capture = [&](const std::string_view state) {
      ui::advance(host);
      auto image = ui::capture(host, dark ? 0xff121720 : 0xffe5ebf3);
      const auto path = directory / std::format("{}-{}.png", dark ? "dark" : "light", state);
      if (!image || !image->save_png(path.string())) {
        throw std::runtime_error(path.string());
      }
      return image;
    };
    car.lamps = 0;
    car.high_beam = 0;
    car.auto_hold = 0;
    const auto idle = capture("idle");
    car.belt_warnings = 1;
    const auto belt = capture("belt");
    car.belt_warnings = 31;
    if (
      !has_single_icon(*belt, *idle)
      || !std::ranges::equal(belt->pixels(), capture("all-belts")->pixels())
    ) {
      return 12;
    }
    car.set_power_light(PowerFlow::Discharging, 1);
    if (!has_single_icon(*capture("belt-plug"), *belt)) {
      return 13;
    }
    car.belt_warnings = 0;
    car.set_power_light(PowerFlow::Discharging, -1);
    car.lamps = 1;
    const auto low = capture("low");
    car.lamps = 0;
    car.high_beam = 1;
    const auto high = capture("high");
    car.lamps = 1;
    const auto both = capture("both");
    car.auto_hold = 1;
    const auto holding = capture("holding");
    if (
      std::ranges::equal(idle->pixels(), low->pixels())
      || std::ranges::equal(idle->pixels(), high->pixels())
      || std::ranges::equal(low->pixels(), high->pixels())
      || std::ranges::equal(low->pixels(), both->pixels())
      || std::ranges::equal(high->pixels(), both->pixels())
      || std::ranges::equal(both->pixels(), holding->pixels())
    ) {
      return 10;
    }
    // 强制断连后两灯均不占位，自动驻车恢复灰色常驻图标。
    car.lamps = -1;
    car.high_beam = -1;
    car.auto_hold = -1;
    if (!std::ranges::equal(idle->pixels(), capture("signals-lost")->pixels())) {
      return 11;
    }
    car.lamps = 1;
    car.high_beam = 1;
    car.auto_hold = 1;
    car.belt_warnings = dark ? 13 : 1;
    car.set_power_light(PowerFlow::Charging, 1);
    car.set_power_light(PowerFlow::Discharging, 0);
    drive_assist().smart_mode = 3;
    drive_assist().smart_tone = 1;
    car.turn_left = 1;
    car.turn_right = 1;
    const auto on = capture("hazard");
    wait(kHazardPhase);
    if (!has_single_icon(*on, *capture("off"), true)) {
      return 1;
    }
    car.turn_left = 0;
    car.turn_right = 0;
    car.turn_right = 1;
    car.turn_left = 1;
    const auto pulse = capture("pulse");
    car.turn_right = 0;
    car.turn_left = 0;
    if (!has_single_icon(*pulse, *capture("pulse-off"), true)) {
      return 2;
    }
    car.turn_left = 1;
    wait(kTurnPairDelay);
    const auto left = capture("left");
    car.turn_left = 0;
    car.turn_right = 1;
    wait(kTurnPairDelay);
    const auto right = capture("right");
    if (std::ranges::equal(left->pixels(), right->pixels())) {
      return 3;
    }
    car.turn_right = 0;
    car.set_power_light(PowerFlow::Charging, 0);
    car.set_power_light(PowerFlow::Discharging, 1);
    car.set_power_light(PowerFlow::Discharging, 0);
    wait(1000ms);
    if (car.power_flow.get() != PowerFlow::Discharging) {
      return 4;
    }
    car.set_power_light(PowerFlow::Discharging, 1);
    capture("discharging");
    host.on_resize(kDesignWidth, kDesignHeight);
    tap(2165, 47);
    if (!shell().modal.get() || shell().sheet.get() != Sheet::Notifications) {
      return 5;
    }
    capture("notifications");
    car.set_power_light(PowerFlow::Discharging, 0);
    wait(kPowerLinger);
    if (car.power_flow.get() != PowerFlow::Idle) {
      return 6;
    }
    car.set_power_light(PowerFlow::Charging, 1);
    car.set_power_light(PowerFlow::Discharging, 1);
    if (car.power_flow.get() != PowerFlow::Unknown) {
      return 7;
    }
    car.set_power_light(PowerFlow::Charging, 0);
    car.set_power_light(PowerFlow::Discharging, 0);
    car.turn_left = -1;
    car.turn_right = -1;
    car.lamps = -1;
    car.high_beam = -1;
    car.auto_hold = -1;
    car.belt_warnings = -1;
    drive_assist().smart_mode = -1;
    drive_assist().smart_tone = 0;
    car.set_power_light(PowerFlow::Charging, -1);
    car.set_power_light(PowerFlow::Discharging, -1);
    if (car.power_flow.get() != PowerFlow::Unknown) {
      return 8;
    }
    capture("unavailable");
    tap(1558, 490);
    if (shell().modal.get()) {
      return 9;
    }
  }
  std::cout << "status bar PASS\n";
  return 0;
}

} // namespace deepal::tests
