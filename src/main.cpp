// 启动 deepal-desktop 并显示一个居中的 Hello 按钮。

import yuri.application;
import yuri.ui;

using namespace yuri;
using namespace yuri::ui;
using namespace yuri::ui::components;
using namespace yuri::ui::layout;

/** 创建并运行应用主窗口。 */
int main() {
  Application::create([](const Application &app) {
    Window window(480, 320, "deepal-desktop"); // 主窗口，标题为项目名
    auto &content = window.content();           // 窗口内容根控件

    // 垂直方向居中排列内容，按钮在水平方向也居中
    content.set_layout(new VBoxLayout(VerticalAlignment::Center));
    auto *const hello = new Button("Hello World", &content); // 唯一的 Hello 按钮
    hello->set_horizontal_alignment(HorizontalAlignment::Center);
    hello->set_vertical_alignment(VerticalAlignment::Center);

    window.show();
    app.run();
  });
  return 0;
}
