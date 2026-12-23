import yuri.application;
import deepal.app.services;
import deepal.views.main_window;

/** 启动车机桌面：登记服务（构造函数完成初始化），创建主窗并运行事件循环。 */
int main() {
  deepal::register_services();
  yuri::Application::create(
    [](const yuri::Application &app) {
      deepal::MainWindow window;
      window.show();
      app.run();
    },
    { .hide_status_bar = true }
  );
  return 0;
}
