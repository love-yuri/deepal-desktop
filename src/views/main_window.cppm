// 车机主界面：状态栏、分屏区和启动栏，外加控制面板、分屏菜单和轻提示。
// 界面自身只保存弹层和菜单的状态；车辆、空调、媒体等数据来自各服务的属性。

module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.views.main_window;

import std;
import yuri.core;
import yuri.ui;
#ifdef _WIN32
import yuri.platform;
#endif
import deepal.constants.layout;
import deepal.controls;
import deepal.app.shell_state;
import deepal.app.platform;
import deepal.services.appearance;
import deepal.services.apps;
import deepal.services.map_host;
import deepal.services.settings;
import deepal.vehicle_control.hvac;
import deepal.vehicle_control.seat;
import deepal.views.deck;
import deepal.views.dock;
import deepal.views.settings_page;
import deepal.views.sheets;
import deepal.views.split;
import deepal.views.status_bar;
import deepal.views.popup;

using namespace yuri::ui;
using layout::Alignment;
using layout::Insets;

namespace deepal {

/**
 * 浮层由窗口单独挂载，Windows 预览需与桌面使用相同的宽度缩放。
 * @param panel 全窗弹层
 * @return 使用桌面设计坐标的弹层
 */
dsl::Create modal_content(dsl::Create panel) {
#ifdef _WIN32
  return dsl::ViewBox()
    .design_size(kDesignWidth, kDesignHeight)
    .stretch(components::Stretch::FitWidth)(std::move(panel))
    .take();
#else
  return panel;
#endif
}

/**
 * 创建不拦截输入的提示胶囊。
 * @param text 提示内容
 * @param top 是否避开中屏地图显示在顶部
 */
dsl::Create capsule(Property<std::string> &text, const bool top) {
  return dsl::Border()
    .background(tone(0xff173355, 0xff154887))
    .radius(48)
    .padding(38, 18)
    .visible(text.map([](const std::string &message) {
      return !message.empty();
    }))
    .align(top ? Alignment::TopCenter : Alignment::BottomCenter)
    .margin(top ? Insets(0, 8, 0, 0) : Insets(0, 0, 0, 202))(
      label(text, 30, 0xffffffff, 0xffffffff).height(42)
    )
    .take();
}

} // namespace deepal

export namespace deepal {

/** 车机主窗。Windows 预览把设计尺寸等比缩放到窗口，Android 按物理像素 1:1 绘制。 */
class MainWindow final : public Window {
public:
  /** 创建原生窗口并挂载主界面；服务须已登记。 */
  MainWindow();

  ~MainWindow() override = default;

#ifdef __ANDROID__
  /** 桌面首帧提交后再放行同进程的地图初始化。 */
  void on_frame_presented() override;
#endif

#ifdef _WIN32
  /**
   * Windows 预览用 Esc 返回，设置页上方的弹层优先处理。
   * @param key 按下的按键
   * @param modifiers 修饰键状态
   */
  void on_key_press(yuri::platform::Key key, yuri::platform::Modifiers modifiers) override;
#endif

private:
  /** 创建分屏布局选择器。 */
  dsl::Create layout_menu();

  /** 执行一个跨面板动作。 */
  void perform(ShellAction action);

  /** 打开系统音乐应用；没有可打开的应用时显示全部应用。 */
  void open_music_app() const;

  Widget *root_ = nullptr;                // 设计坐标下的主界面根节点
  Deck *deck_ = nullptr;                  // 分屏区
  DropModal *controls_ = nullptr;         // 控制面板弹层
  DropModal *layout_ = nullptr;           // 分屏布局弹层
  ControlSheets *sheets_ = nullptr;       // 控制面板内容
  SettingsPage *settings_page_ = nullptr; // 设置页
  StatusBar *status_ = nullptr;           // 顶部状态栏
#ifdef __ANDROID__
  bool first_frame_ = true; // 每个原生窗口只通知一次
#endif
};

} // namespace deepal

namespace deepal {

#ifdef __ANDROID__
void MainWindow::on_frame_presented() {
  Window::on_frame_presented();
  if (std::exchange(first_frame_, false)) {
    invoke_host("onDesktopPresented", "()Z", nullptr);
  }
}

// 车机上主窗口半透明：托管卡片由 GL 擦成透明，画面由系统把下层窗口合成上来。
MainWindow::MainWindow() :
  Window(
    kDesignWidth,
    kDesignHeight,
    "deepal-desktop",
    yuri::ui::WindowHints { .transparent = true }
  ) {
#else
MainWindow::MainWindow() : Window(kDesignWidth, kDesignHeight, "deepal-desktop") {
#endif
  // 首帧之前同步一次系统外观，避免第一帧用默认主题；之后的更新由平台在配置变化时推送。
  appearance().refresh();
  settings().apply();
  auto root = dsl::Layers().ref(root_)(
    dsl::Image().source(appearance().dark.map([](const bool dark) {
      return image(dark ? "halo-dark" : "halo-light");
    })),
    dsl::Component<Deck>().margin(Insets(0, kTopBarHeight, 0, kDockHeight)).ref(deck_),
    dsl::Component<StatusBar>()
      .height(kTopBarHeight)
      .valignment(layout::VerticalAlignment::Top)
      .ref(status_),
    dsl::Component<Dock>()
      .visible(true)
      .height(kDockHeight)
      .valignment(layout::VerticalAlignment::Bottom),
    // 设置页最后绘制，图标放大时才能盖住底栏入口；页面内容仍限制在顶栏与底栏之间。
    dsl::Component<SettingsPage>()
      .margin(Insets(0, kTopBarHeight, 0, kDockHeight))
      .ref(settings_page_)
  );
#ifdef _WIN32
  // Windows 预览缩放绘制
  if (const auto scale = this->scale(); scale > 0.f && scale != 1.f) {
    set_content_size(
      static_cast<std::uint32_t>(std::lround(kDesignWidth / scale)),
      static_cast<std::uint32_t>(std::lround(kDesignHeight / scale))
    );
  }
  dsl::ViewBox()
    .design_size(kDesignWidth, kDesignHeight)
    .stretch(components::Stretch::FitWidth)(std::move(root))
    .mount(&content());
#else
  // 车机内容区就是 2560×1440，直接按物理像素布局和绘制。
  // 用外层叠层包住界面根节点，使它成为窗口内容区的子控件：两个模态弹层按不同锚点区分。
  dsl::Layers()(std::move(root)).mount(&content());
#endif

  // 开合动画期间保留分屏画面，等设置页完全收起后才允许应用接收触摸。
  bind(settings_page_->phase, [this](const SettingsPage::Phase phase) {
    deck_->set_enabled(phase == SettingsPage::Phase::Closed);
    deck_->set_visible(phase != SettingsPage::Phase::Open);
  });

  dsl::Popup(shell().modal)
    .placement(Placement::Cover)
    .modal()
    .dismiss_on_escape()
    .dismiss_on_focus_lost()
    .content(modal_content(
      dsl::Component<DropModal>()
        .ref(controls_)
        .configure([this](DropModal &view) {
          view.mount(shell().modal, dsl::Component<ControlSheets>().center().ref(sheets_).take());
        })
        .take()
    ))
    .install(content());
  dsl::mount_into(*root_, capsule(deck_->hint, false))->set_hit_test_mode(HitTestMode::Ignore);
#ifdef __ANDROID__
  constexpr bool kTopToast = true;
#else
  constexpr bool kTopToast = false;
#endif
  dsl::mount_into(*root_, capsule(shell().toast, kTopToast))
    ->set_hit_test_mode(HitTestMode::Ignore);
  // 浮层按锚点区分：布局菜单装在主界面根节点上，与装在窗口根的控制面板是两个独立的浮层。
  dsl::Popup(deck_->menu)
    .placement(Placement::Cover)
    .modal()
    .dismiss_on_escape()
    .dismiss_on_focus_lost()
    .content(modal_content(
      dsl::Component<DropModal>()
        .ref(layout_)
        .configure([this](DropModal &view) {
          view.mount(deck_->menu, layout_menu());
        })
        .take()
    ))
    .install(*root_);

  connect<&MainWindow::perform>(shell().actions);
  connect<&Deck::open_app>(shell().open_app, deck_);
  connect<&ShellState::notify>(hvac().failed, &shell());
  connect<&ShellState::notify>(settings().messages, &shell());
#ifdef __ANDROID__
  const auto intercept = [this](bool) {
    const bool modal = shell().modal.get() || deck_->menu.get() || shell().settings.get();
    const jvalue args[] = { { .z = static_cast<jboolean>(modal || shell().performance.get()) },
                            { .z = static_cast<jboolean>(modal) } };
    invoke_host("interceptBack", "(ZZ)Z", args);
  };
  bind(shell().modal, intercept);
  bind(shell().performance, intercept);
  bind(deck_->menu, intercept);
  bind(shell().settings, intercept);
#endif
}

#ifdef _WIN32
void MainWindow::on_key_press(
  const yuri::platform::Key key,
  const yuri::platform::Modifiers modifiers
) {
  // 在框架关闭弹层前记录顶层页面，避免一次返回同时收起两层。
  const bool dismiss_settings = key == yuri::platform::Key::Escape && shell().settings.get()
                                && !shell().modal.get() && !deck_->menu.get();
  Window::on_key_press(key, modifiers);
  if (dismiss_settings) {
    perform(ShellAction::Dismiss);
  }
}
#endif

dsl::Create MainWindow::layout_menu() {
  const auto close = [this] {
    layout_->dismiss();
  };
  const auto row = [this, close](const Mode mode, const std::string_view title) {
    // 用比例缩略图预览目标布局，不让用户先读懂 2:1、1:2 再猜所在位置。
    std::vector<dsl::Create> columns;
    const auto add = [&](const float weight, const bool selected) {
      columns.push_back(
        dsl::Border()
          .width(0)
          .flex(weight)
          .radius(6)
          .background(selected ? tone(0xff115fcc, 0xff9bceff) : tone(0xff7f91a9, 0xff8194ad))
          .take()
      );
    };
    if (mode == Mode::Triple) {
      add(1, false);
      add(1.3f, false);
      add(1, false);
    } else if (mode == Mode::WideLeft) {
      add(2, true);
      add(1, false);
    } else if (mode == Mode::WideRight) {
      add(1, false);
      add(2, true);
    } else {
      add(1, true);
    }
    return tap(
             [this, close, mode] {
               close();
               deck_->select(deck_->selected.get(), mode);
             },
             dsl::Border()
               .background(style::fill())
               .radius(24)
               .padding(28, 0)(dsl::HBox(30)(
                 dsl::HBox(5).fixed_size(92, 50).vcenter()(std::move(columns)),
                 label(title, style::kBody).content_align(Alignment::CenterLeft)
               )),
             24.f
    )
      .fixed_size(660, 88);
  };
  const auto action =
    combine(deck_->selected, deck_->app_title, [](const Panel panel, const std::string &app) {
      if (panel == Player && !app.empty()) {
        return std::string("独立打开应用");
      }
#ifdef __ANDROID__
      if (panel == Player)
        return std::string("打开音乐");
#endif
      constexpr std::string_view kTitles[] = { "车辆信息", "打开导航", "播放队列" };
      return std::string(kTitles[panel]);
    });
  return dsl::Border()
    .fixed_size(740, 680)
    .center()
    .radius(style::kSheetRadius)
    .padding(40)
    .background(style::surface())(dsl::VBox(14)(
      dsl::HBox().height(90).flex(0)(
        label("分屏布局", 44, 0xff171834, 0xfff4f7ff, true).content_align(Alignment::CenterLeft),
        close_button(close)
      ),
      row(Mode::Triple, "三分屏"),
      row(Mode::WideLeft, "左侧大窗"),
      row(Mode::WideRight, "右侧大窗"),
      row(Mode::Full, "全屏"),
      tap(
        [this, close] {
          close();
          if (deck_->selected.get() == Player && !deck_->app_title.get().empty()) {
            if (!apps().launch()) {
              shell().notify("应用无法启动");
            }
            return;
          }
          constexpr ShellAction kActions[] = {
            ShellAction::ShowVehicle, ShellAction::OpenMap, ShellAction::OpenMusic
          };
          perform(kActions[deck_->selected.get()]);
        },
        dsl::Border().radius(24).background(style::surface())(
          label(action, 32, style::kLink, style::kLinkDark, true)
        ),
        24.f
      )
        .fixed_size(660, 88)
    ))
    .take();
}

void MainWindow::open_music_app() const {
  const auto catalog = apps().list();
  for (const auto prefix : {
         "com.tinnove.qqmusic/",
         "com.tencent.qqmusiccar/",
         "com.tencent.qqmusic/",
         "com.netease.cloudmusic/",
       }) {
    const auto found = std::ranges::find_if(catalog, [prefix](const AppEntry &entry) {
      return entry.component.starts_with(prefix);
    });
    if (found != catalog.end()) {
      deck_->open_app(*found);
      return;
    }
  }
  shell().open(Sheet::Apps);
}

void MainWindow::perform(const ShellAction action) {
  switch (action) {
    case ShellAction::ExitDesktop:
#ifdef __ANDROID__
      if (invoke_host("exitDesktop", "()Z", nullptr)) {
        return;
      }
#endif
      close();
      break;
    case ShellAction::Dismiss:
      if (shell().modal.get() && controls_) {
        controls_->dismiss();
      } else if (deck_->menu.get() && layout_) {
        layout_->dismiss();
      } else if (shell().settings.get()) {
        shell().settings = false;
      } else {
        shell().performance = false;
      }
      break;
    case ShellAction::Home: deck_->home(); break;
    case ShellAction::ShowVehicle: deck_->select(Garage, Mode::Full); break;
    case ShellAction::OpenMap:
      if (!map().launch()) {
        shell().notify("未找到可启动的导航应用");
      }
      break;
    case ShellAction::OpenMusic:
      // 车机打开音乐应用；桌面预览没有系统音乐应用，显示播放队列。
#ifdef __ANDROID__
      open_music_app();
#else
      deck_->show_queue();
#endif
      break;
    case ShellAction::LaunchMusicApp: open_music_app(); break;
    case ShellAction::MediaAccess:
#ifdef __ANDROID__
      if (invoke_host("openMediaAccessSettings", "()Z", nullptr)) {
        return;
      }
#endif
      shell().notify("无法打开通知使用权设置");
      break;
    case ShellAction::OpenSeats:
      if (!seat().open_settings()) {
        shell().notify("当前设备无法打开座椅设置");
      }
      break;
  }
}

} // namespace deepal
