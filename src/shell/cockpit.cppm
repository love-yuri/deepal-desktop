export module deepal.cockpit;

import std;
import yuri.core;
import yuri.ui;
import deepal.controls;
import deepal.split;
import deepal.deck;
import deepal.bar_state;
import deepal.status;
import deepal.dock;
import deepal.sheets;
import deepal.vehicle_data;
import deepal.map_host;

using namespace yuri::ui;
using layout::Alignment;
using layout::Insets;

export namespace deepal {

/** 注册平台服务和共享状态；控件归父节点所有。 */
void register_services();

/** 一次挂载座舱布局，运行期间只更新属性。 */
class Cockpit final : public Widget {
public:
  /**
   * 初始化座舱视图。
   * @param parent 窗口内容区
   */
  explicit Cockpit(Widget *parent);

  /** 取消定时器并断开桌面动作。 */
  ~Cockpit() override;

private:
  /** 创建布局选择器。 */
  dsl::Create layout_menu();

  /** 更新低频平台快照和演示播放时钟。 */
  void tick();

  /**
   * 执行跨面板动作。
   * @param command 桌面动作或提示文本
   */
  void perform(std::string command);

  VehicleSource &source_ = *yuri::injector->get_required_service<VehicleSource>(); // 只读车况服务
  MapHost &map_ = *yuri::injector->get_required_service<MapHost>();                // 导航宿主
  Deck *deck_ = nullptr;                                                           // 分屏区
  StatusBar *status_ = nullptr;                                                    // 顶部状态栏
  Property<std::string> toast_;                                                     // 轻提示
  std::shared_ptr<bool> life_ = std::make_shared<bool>();                           // 投递生命周期
  std::uint32_t timer_ = 0;                                                        // 低频刷新
  std::optional<std::uint32_t> dismiss_;                                             // 提示关闭任务
};

} // namespace deepal

namespace deepal {

void register_services() {
  yuri::injector->add_singleton<VehicleSource>();
  yuri::injector->add_singleton<MapHost>();
  yuri::injector->add_singleton<DesktopState>();
  yuri::injector->add_singleton<BarState>();
}

/**
 * 创建不拦截输入的提示胶囊。
 * @param text 提示内容
 * @param top 是否避开中屏地图显示在顶部
 */
dsl::Create capsule(Property<std::string> &text, const bool top) {
  return dsl::Border().background(tone(0xff173355, 0xff154887)).radius(48).padding(38, 18)
    .visible(text.map([](const std::string &message) { return !message.empty(); }))
    .align(top ? Alignment::TopCenter : Alignment::BottomCenter)
    .margin(top ? Insets(0, 8, 0, 0) : Insets(0, 0, 0, 202))(
      label(text, 30, 0xffffffff, 0xffffffff).height(42)
    ).take();
}

Cockpit::Cockpit(Widget *parent) : Widget(parent) {
  auto &state = desktop();
#ifdef _WIN32
  if (const auto *theme = std::getenv("DEEPAL_DARK")) state.dark = std::string_view(theme) == "1";
#endif
  state.vehicle.set(source_.snapshot());
  state.command = [this](std::string command) { perform(std::move(command)); };
  dsl::Layers()(
    dsl::Image().source(state.dark.map([](const bool dark) { return image(dark ? "halo-dark" : "halo-light"); })),
    dsl::Component<Deck>().margin(Insets(0, 94, 0, 162)).ref(deck_),
    dsl::Component<StatusBar>().height(94).valignment(layout::VerticalAlignment::Top).ref(status_),
    dsl::Component<Dock>().height(162).valignment(layout::VerticalAlignment::Bottom)
  ).mount(this);
  dsl::Popup(state.modal).placement(Placement::Cover).modal().dismiss_on_escape().dismiss_on_focus_lost()
    .content(dsl::Component<ControlSheets>()).install(*parent);
  dsl::mount_into(*this, capsule(deck_->hint, false))->set_hit_test_mode(HitTestMode::Ignore);
#ifdef __ANDROID__
  constexpr bool kTopToast = true;
#else
  constexpr bool kTopToast = false;
#endif
  dsl::mount_into(*this, capsule(toast_, kTopToast))->set_hit_test_mode(HitTestMode::Ignore);
  dsl::Popup(deck_->menu).placement(Placement::Cover).modal().dismiss_on_escape().dismiss_on_focus_lost()
    .content(layout_menu()).install(*this);
  tick();
  timer_ = yuri::timer::interval(1000, [this, token = std::weak_ptr(life_)] {
    dispatcher.post([this, token] {
      if (!token.expired()) tick();
    });
  });
}

Cockpit::~Cockpit() {
  life_.reset();
  desktop().command = {};
  yuri::timer::cancel(timer_);
  if (dismiss_) yuri::timer::cancel(*dismiss_);
}

dsl::Create Cockpit::layout_menu() {
  const auto close = [this] { deck_->menu = false; };
  const auto row = [this, close](const Mode mode, const std::string_view title) {
    return tap([this, close, mode] {
      close();
      deck_->select(deck_->selected.get(), mode);
    }, dsl::Border().background(tone(0x1a516b8f, 0x1ebec8de)).radius(24)(label(title, 30))).fixed_size(660, 88);
  };
  const auto action = deck_->selected.map([](const Panel panel) {
    constexpr std::string_view kTitles[] = {"车辆信息", "打开导航", "播放队列"};
    return std::string(kTitles[panel]);
  });
  return dsl::Layers()(
    tap(close, dsl::Border().background(0x420b1829)),
    dsl::Border().fixed_size(740, 680).center().radius(42).padding(40).background(tone(0xffffffff, 0xff222428))(
      dsl::VBox(14)(
        dsl::HBox().height(90).flex(0)(
          label("分屏布局", 44, 0xff171834, 0xfff4f7ff, true).content_align(Alignment::CenterLeft),
          tap(close, icon("close", 44, 0xff171834, 0xfff4f7ff).center()).fixed_size(88, 88)
        ),
        row(Mode::Triple, "三分屏"),
        row(Mode::WideLeft, "2 : 1　当前窗口居左"),
        row(Mode::WideRight, "1 : 2　当前窗口居右"),
        row(Mode::Full, "当前窗口全屏"),
        tap([this, close] {
          close();
          constexpr std::string_view kActions[] = {"@vehicle", "@map", "@music"};
          perform(std::string(kActions[deck_->selected.get()]));
        }, dsl::Border().radius(24).background(tone(0x1a516b8f, 0x1ebec8de))(label(action, 30))).fixed_size(660, 88)
      )
    )
  ).take();
}

void Cockpit::tick() {
  const auto fields = [](const VehicleData &snapshot) {
    return std::tie(snapshot.range_km, snapshot.battery, snapshot.minutes, snapshot.trip_km, snapshot.consumption,
                    snapshot.gear, snapshot.locked, snapshot.lamps, snapshot.outside);
  };
  const auto latest = source_.snapshot();
  if (fields(latest) != fields(desktop().vehicle.get())) desktop().vehicle.set(latest);
  status_->tick();
  deck_->tick();
}

void Cockpit::perform(std::string command) {
  if (command.empty()) return;
  if (command == "@theme") desktop().dark = !desktop().dark.get();
  else if (command == "@home") deck_->select(Garage, Mode::Triple);
  else if (command == "@vehicle") deck_->select(Garage, Mode::Full);
  else if (command == "@music") deck_->show_queue();
  else if (command == "@map") {
    if (!map_.launch()) perform("未找到可启动的导航应用");
  } else {
    if (dismiss_) yuri::timer::cancel(*dismiss_);
    toast_ = std::move(command);
    dismiss_ = yuri::timer::timeout(1800, [clear = toast_.setter()] {
      dispatcher.post([clear] { clear(std::string()); });
    });
  }
}

} // namespace deepal
