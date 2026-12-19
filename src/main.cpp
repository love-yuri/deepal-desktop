#ifdef _WIN32
#define NOMINMAX
#include <windows.h>
#endif

import std;
import yuri.application;
import yuri.ui;
import deepal.cockpit;

/** 初始化座舱服务与自适应主窗。 */
int main() {
#ifdef _WIN32
  std::array<wchar_t, 32768> path {};
  if (GetModuleFileNameW(nullptr, path.data(), static_cast<DWORD>(path.size()))) {
    std::filesystem::current_path(std::filesystem::path(path.data()).parent_path());
  }
#endif
  yuri::Application::create([](const yuri::Application &app) {
    deepal::register_services();
    yuri::ui::Window window(2560, 1300, "deepal-desktop");
#ifdef _WIN32
    if (const auto scale = window.scale(); scale > 0.f && scale != 1.f) {
      window.set_content_size(static_cast<std::uint32_t>(std::lround(2560 / scale)), static_cast<std::uint32_t>(std::lround(1300 / scale)));
    }
#endif
    window.set_design_width(2560);
    namespace dsl = yuri::ui::dsl;
    dsl::Layers()(dsl::Component<deepal::Cockpit>()).mount(&window.content());
    window.show();
    app.run();
  }, {.hide_status_bar = true});
  return 0;
}
