export module deepal.sheets;

import std;
import yuri.ui;
import deepal.controls;
import deepal.bar_state;

using namespace yuri::ui;
using layout::Alignment;

export namespace deepal {

/** 控制栏复用同一个模态浮层，切换内容时保留演示设置。 */
class ControlSheets final : public Widget {
public:
  /**
   * 创建遮罩和当前控制面板。
   * @param parent 浮层根节点
   */
  explicit ControlSheets(Widget *parent);

private:
  /** 构建应用入口列表。 */
  dsl::Create apps();

  /**
   * 创建带有数值标签的滑杆。
   * @param name 调节项名称
   * @param value 原始值
   * @param minimum 最小值
   * @param maximum 最大值
   */
  dsl::Create adjustment(std::string_view name, Property<int> &value, int minimum, int maximum);

  Property<int> fan_ {3};     // 风量档位
  Property<int> volume_ {35}; // 媒体音量百分比
};

} // namespace deepal

namespace deepal {

ControlSheets::ControlSheets(Widget *parent) : Widget(parent) {
  const auto &sheet = bar_state().sheet;
  const auto close = [] { bar_state().close(); };
  const auto title = sheet.map([](const Sheet current) {
    constexpr std::string_view kNames[] = {"通知", "驾驶员资料", "双区空调", "媒体音量", "蓝牙电话", "全部应用"};
    return std::string(kNames[static_cast<int>(current)]);
  });
  const auto message = [](const Sheet current, const std::string_view text) {
    return label(text, 30).height(60).content_align(Alignment::CenterLeft).visible(bar_state().sheet == current);
  };
  dsl::Layers()(
    tap(close, dsl::Border().background(0x420b1829)),
    dsl::Border().width(740).center().radius(42).padding(48, 36).background(tone(0xffffffff, 0xff222428))(
      dsl::VBox(24)(
        dsl::HBox().height(88)(
          label(title, 44, 0xff171834, 0xfff4f7ff, true).content_align(Alignment::CenterLeft),
          tap(close, icon("close", 46, 0xff171834, 0xfff4f7ff).center()).fixed_size(88, 88)
        ),
        message(Sheet::Notifications, "暂无新通知"),
        message(Sheet::Profile, "驾驶员资料尚未接入"),
        message(Sheet::Phone, "蓝牙电话尚未连接"),
#ifdef _WIN32
        dsl::VBox(22).visible(sheet == Sheet::Climate)(
          adjustment("主驾温度", bar_state().driver, 32, 64),
          adjustment("副驾温度", bar_state().passenger, 32, 64),
          adjustment("风量", fan_, 0, 8)
        ),
        dsl::VBox().visible(sheet == Sheet::Volume)(adjustment("媒体音量", volume_, 0, 100)),
#else
        message(Sheet::Climate, "尚未连接车辆空调，当前无法调节"),
        message(Sheet::Volume, "请使用车机音量键调节媒体音量"),
#endif
        apps()
      )
    )
  ).mount(this);
}

dsl::Create ControlSheets::apps() {
  const auto row = [](const std::string_view text, std::function<void()> action) {
    return tap(std::move(action), dsl::Border().radius(24).background(tone(0x1a516b8f, 0x1ebec8de))(label(text, 30))).height(88);
  };
  const auto command = [](const std::string_view key) {
    return [key] { bar_state().close(); desktop().command(std::string(key)); };
  };
  return dsl::VBox(14).visible(bar_state().sheet == Sheet::Apps)(
    row("车辆控制", command("@vehicle")), row("打开导航", command("@map")), row("播放队列", command("@music")),
    row("蓝牙电话", [] { bar_state().open(Sheet::Phone); }), row("双区空调", [] { bar_state().open(Sheet::Climate); })
  ).take();
}

dsl::Create ControlSheets::adjustment(const std::string_view name, Property<int> &value, const int minimum, const int maximum) {
  const auto display = value.map([name, minimum](const int current) {
    return std::format("{}   {}", name, minimum == 32 ? temperature(current) : std::to_string(current));
  });
  const float span = static_cast<float>(maximum - minimum);
  const auto fraction = value.map([minimum, span](const int current) { return (current - minimum) / span; });
  return dsl::VBox()(
    label(display, 30).height(46).content_align(Alignment::CenterLeft),
    slider(fraction, [&value, minimum, span](const float ratio) {
      value = minimum + static_cast<int>(std::lround(ratio * span));
    }).height(72)
  ).take();
}

} // namespace deepal
