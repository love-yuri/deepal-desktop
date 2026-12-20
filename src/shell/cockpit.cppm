module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.cockpit;

import deepal.android_host;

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
import deepal.app_host;
import deepal.climate;
import deepal.popup;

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
  Modal *controls_ = nullptr;
  Modal *layout_ = nullptr;
  ControlSheets *sheets_ = nullptr;                                                // 控制面板内容
  StatusBar *status_ = nullptr;                                                    // 顶部状态栏
  Property<std::string> toast_;                                                     // 轻提示
  std::shared_ptr<bool> life_ = std::make_shared<bool>();                           // 投递生命周期
  std::uint32_t timer_ = 0;                                                        // 低频刷新
  std::optional<std::uint32_t> dismiss_;                                             // 提示关闭任务
};

} // namespace deepal

namespace deepal {

#ifdef __ANDROID__
// 仅在原生 UI 线程读取和清空，Android 主线程只负责投递。
std::function<void()> dismiss_overlay;
extern "C" JNIEXPORT void JNICALL Java_dev_deepal_desktop_DesktopActivity_dismissOverlay(JNIEnv *, jobject) {
  dispatcher.post([] { if (dismiss_overlay) dismiss_overlay(); });
}
#endif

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

/** 原生界面跟随车机日夜模式及动画设置，不通过时钟暗藏外观开关。 */
void sync_appearance() {
#ifdef __ANDROID__
  with_host([](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "appearance", "()I");
    if (!id) return false;
    const int flags = env->CallIntMethod(activity, id);
    desktop().dark = (flags & 1) != 0;
    desktop().reduce_motion = (flags & 2) != 0;
    desktop().text_scale = static_cast<float>(flags >> 8) / 100.f;
    return true;
  });
#endif
}

Cockpit::Cockpit(Widget *parent) : Widget(parent) {
  auto &state = desktop();
#ifdef _WIN32
  if (const auto *theme = std::getenv("DEEPAL_DARK")) state.dark = std::string_view(theme) == "1";
#endif
  sync_appearance();
  state.vehicle.set(source_.snapshot());
  state.open_app = [this](const AppEntry &app) { deck_->open_app(app); };
  state.command = [this](std::string command) { perform(std::move(command)); };
  dsl::Layers()(
    dsl::Image().source(state.dark.map([](const bool dark) { return image(dark ? "halo-dark" : "halo-light"); })),
    dsl::Component<Deck>().margin(Insets(0, 94, 0, 162)).ref(deck_),
    dsl::Component<StatusBar>().height(94).valignment(layout::VerticalAlignment::Top).ref(status_),
    dsl::Component<Dock>().height(162).valignment(layout::VerticalAlignment::Bottom)
  ).mount(this);
  dsl::Popup(state.modal).placement(Placement::Cover).modal().dismiss_on_escape().dismiss_on_focus_lost()
    .content(dsl::Component<Modal>().ref(controls_).configure([this](Modal &view) {
      view.mount(desktop().modal, dsl::Component<ControlSheets>().center().ref(sheets_).take());
    })).install(*parent);
  dsl::mount_into(*this, capsule(deck_->hint, false))->set_hit_test_mode(HitTestMode::Ignore);
#ifdef __ANDROID__
  constexpr bool kTopToast = true;
#else
  constexpr bool kTopToast = false;
#endif
  dsl::mount_into(*this, capsule(toast_, kTopToast))->set_hit_test_mode(HitTestMode::Ignore);
  dsl::Popup(deck_->menu).placement(Placement::Cover).modal().dismiss_on_escape().dismiss_on_focus_lost()
    .content(dsl::Component<Modal>().ref(layout_).configure([this](Modal &view) {
      view.mount(deck_->menu, layout_menu());
    })).install(*this);
#ifdef __ANDROID__
  dismiss_overlay = [this] { perform("@dismiss"); };
  const auto intercept = [this](bool) {
    const bool modal = desktop().modal.get() || deck_->menu.get();
    const jvalue args[] = {{.z = static_cast<jboolean>(modal || desktop().performance.get())},
                           {.z = static_cast<jboolean>(modal)}};
    invoke_host("interceptBack", "(ZZ)Z", args);
  };
  bind(state.modal, intercept);
  bind(state.performance, intercept);
  bind(deck_->menu, intercept);
#endif
  tick();
  timer_ = yuri::timer::interval(1000, [this, token = std::weak_ptr(life_)] {
    dispatcher.post([this, token] {
      if (!token.expired()) tick();
    });
  });
}

Cockpit::~Cockpit() {
  life_.reset();
#ifdef __ANDROID__
  dismiss_overlay = {};
#endif
  desktop().command = {};
  desktop().open_app = {};
  yuri::timer::cancel(timer_);
  if (dismiss_) yuri::timer::cancel(*dismiss_);
}

dsl::Create Cockpit::layout_menu() {
  const auto close = [this] { layout_->dismiss(); };
  const auto row = [this, close](const Mode mode, const std::string_view title) {
    // 用比例缩略图预览目标布局，不让用户先读懂 2:1、1:2 再猜所在位置。
    std::vector<dsl::Create> columns;
    const auto add = [&](float weight, bool selected) {
      columns.push_back(dsl::Border().width(0).flex(weight).radius(6).background(
        selected ? tone(0xff115fcc, 0xff9bceff) : tone(0xff7f91a9, 0xff8194ad)).take());
    };
    if (mode == Mode::Triple) { add(1, false); add(1.3f, false); add(1, false); }
    else if (mode == Mode::WideLeft) { add(2, true); add(1, false); }
    else if (mode == Mode::WideRight) { add(1, false); add(2, true); }
    else add(1, true);
    return tap([this, close, mode] {
      close();
      deck_->select(deck_->selected.get(), mode);
    }, dsl::Border().background(style::fill()).radius(24).padding(28, 0)(
      dsl::HBox(30)(
        dsl::HBox(5).fixed_size(92, 50).vcenter()(std::move(columns)),
        label(title, style::kBody).content_align(Alignment::CenterLeft)
      )
    ), 24.f).fixed_size(660, 88);
  };
  const auto action = combine(deck_->selected, deck_->app_title, [](const Panel panel, const std::string &app) {
    if (panel == Player && !app.empty()) return std::string("独立打开应用");
#ifdef __ANDROID__
    if (panel == Player) return std::string("打开音乐");
#endif
    constexpr std::string_view kTitles[] = {"车辆信息", "打开导航", "播放队列"};
    return std::string(kTitles[panel]);
  });
  return dsl::Border().fixed_size(740, 680).center().radius(style::kSheetRadius).padding(40).background(style::surface())(
      dsl::VBox(14)(
        dsl::HBox().height(90).flex(0)(
          label("分屏布局", 44, 0xff171834, 0xfff4f7ff, true).content_align(Alignment::CenterLeft),
          close_button(close)
        ),
        row(Mode::Triple, "三分屏"),
        row(Mode::WideLeft, "左侧大窗"),
        row(Mode::WideRight, "右侧大窗"),
        row(Mode::Full, "全屏"),
        tap([this, close] {
          close();
          if (deck_->selected.get() == Player && !deck_->app_title.get().empty()) {
            if (!AppHost::launch()) perform("应用无法启动");
            return;
          }
          constexpr std::string_view kActions[] = {"@vehicle", "@map", "@music"};
          perform(std::string(kActions[deck_->selected.get()]));
        }, dsl::Border().radius(24).background(style::surface())(label(action, 32, style::kLink, style::kLinkDark, true)), 24.f).fixed_size(660, 88)
      )
    ).take();
}

void Cockpit::tick() {
  sync_appearance();
  const auto latest = source_.snapshot();
  if (latest != desktop().vehicle.get()) desktop().vehicle.set(latest);
  bar_state().sync(climate_snapshot());
  status_->tick();
  if (sheets_ != nullptr) sheets_->tick();
  deck_->tick();
}

void Cockpit::perform(std::string command) {
  if (command.empty()) return;
  if (command == "@theme") desktop().dark = !desktop().dark.get();
  else if (command == "@dismiss") {
    if (desktop().modal.get() && controls_) controls_->dismiss();
    else if (deck_->menu.get() && layout_) layout_->dismiss();
    else desktop().performance = false;
  }
  else if (command == "@home") deck_->home();
  else if (command == "@vehicle") deck_->select(Garage, Mode::Full);
  else if (command == "@openMusic") {
    const auto apps = AppHost::list();
    for (const auto prefix : {"com.tinnove.qqmusic/", "com.tencent.qqmusiccar/", "com.tencent.qqmusic/", "com.netease.cloudmusic/"}) {
      const auto found = std::ranges::find_if(apps, [prefix](const AppEntry &entry) { return entry.component.starts_with(prefix); });
      if (found != apps.end()) return deck_->open_app(*found);
    }
    bar_state().open(Sheet::Apps);
  }
  else if (command == "@music") {
#ifdef __ANDROID__
    perform("@openMusic");
#else
    deck_->show_queue();
#endif
  }
  else if (command == "@mediaAccess") {
#ifdef __ANDROID__
    if (invoke_host("openMediaAccessSettings", "()Z", nullptr)) return;
#endif
    perform("无法打开通知使用权设置");
  }
  else if (command == "@seats") {
#ifdef __ANDROID__
    if (invoke_host("openClimateSettings", "()Z", nullptr)) return;
#endif
    perform("当前设备无法打开座椅设置");
  }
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
