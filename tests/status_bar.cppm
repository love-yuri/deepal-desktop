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
 * 比较两帧，只有黄色双闪灯的区域应该变化，后面的文字和图标必须保持原位。
 * @param on 亮灯时的顶栏
 * @param off 熄灯时的顶栏
 * @return 是否仅有一盏黄色灯闪烁
 */
bool has_hazard_blink(const yuri::graphics::Image &on, const yuri::graphics::Image &off) {
  const auto lit = on.pixels();
  const auto dark = off.pixels();
  int yellow = 0;
  int first = on.width();
  int last = 0;
  for (std::size_t i = 0; i < lit.size(); i += 4) {
    if (lit[i] == dark[i] && lit[i + 1] == dark[i + 1] && lit[i + 2] == dark[i + 2]) {
      continue;
    }
    const int x = static_cast<int>((i / 4) % on.width());
    first = std::min(first, x);
    last = std::max(last, x);
    if (lit[i] > 230 && lit[i + 1] > 170 && lit[i + 2] < 80) {
      ++yellow;
    }
  }
  return yellow > 200 && last - first < 48;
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
    capture("idle");
    car.belt_warnings = dark ? 13 : 1;
    car.set_power_light(PowerFlow::Charging, 1);
    car.set_power_light(PowerFlow::Discharging, 0);
    drive_assist().smart_mode = 3;
    drive_assist().smart_tone = 1;
    car.turn_left = 1;
    car.turn_right = 1;
    const auto on = capture("hazard");
    wait(kHazardPhase);
    if (!has_hazard_blink(*on, *capture("off"))) {
      return 1;
    }
    car.turn_left = 0;
    car.turn_right = 0;
    car.turn_right = 1;
    car.turn_left = 1;
    const auto pulse = capture("pulse");
    car.turn_right = 0;
    car.turn_left = 0;
    if (!has_hazard_blink(*pulse, *capture("pulse-off"))) {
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
    host.on_resize(kDesignWidth, 600);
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
    car.belt_warnings = -1;
    car.set_power_light(PowerFlow::Charging, -1);
    car.set_power_light(PowerFlow::Discharging, -1);
    if (car.power_flow.get() != PowerFlow::Unknown) {
      return 8;
    }
    capture("unavailable");
    tap(1558, 200);
    if (shell().modal.get()) {
      return 9;
    }
  }
  std::cout << "status bar PASS\n";
  return 0;
}

} // namespace deepal::tests
