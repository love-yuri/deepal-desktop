import std;
import yuri.application;
#ifdef _WIN32
import deepal.tests.sr_card;
import deepal.tests.status_bar;
import deepal.windows.window_icon;
#endif
import deepal.app.services;
import deepal.views.main_window;

/** 启动车机桌面：登记服务（构造函数完成初始化），创建主窗并运行事件循环。 */
#ifdef _WIN32
int main(const int argc, char **argv) {
  deepal::register_services();
  if (argc == 3 && std::string_view(argv[1]) == "--check-sr") {
    return deepal::tests::check_sr(argv[2]);
  }
  if (argc == 3 && std::string_view(argv[1]) == "--check-status") {
    return deepal::tests::check_status(argv[2]);
  }
#else
int main() {
  deepal::register_services();
#endif
  yuri::Application::create(
    [](const yuri::Application &app) {
      deepal::MainWindow window;
#ifdef _WIN32
      deepal::set_window_icon(window.native_window().native_handle());
#endif
      window.show();
      app.run();
    },
    { .hide_status_bar = true }
  );
  return 0;
}
