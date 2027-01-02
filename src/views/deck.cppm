module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.views.deck;

import std;
import yuri.core;
import yuri.ui;
import yuri.graphics;
import deepal.constants.layout;
import deepal.controls;
import deepal.views.split;
import deepal.services.map_host;
import deepal.services.apps;
import deepal.services.display_card;
import deepal.views.vehicle;
import deepal.views.navigation;
import deepal.views.map_settings;
import deepal.views.music;
import deepal.views.performance;
import deepal.app.platform;
import deepal.app.shell_state;
import deepal.services.appearance;
import deepal.app.scheduler;

using namespace yuri::ui;
using components::DragHandle;
using components::Border;
using yuri::graphics::Rect;
using animation::CubicBezier;

namespace deepal {

#ifdef __ANDROID__
/** 拖柄捕获期间暂关原厂状态栏触摸，避免顶部全屏手势把卡片拖动识别为通知中心下拉。 */
void guard_system_bar(const bool active) {
  jvalue arg {};
  arg.z = active ? JNI_TRUE : JNI_FALSE;
  invoke_host("systemBarGuard", "(Z)Z", &arg);
}
#else
void guard_system_bar(const bool) {}
#endif

} // namespace deepal

export namespace deepal {

/** 保留三个面板的控件树，只在分屏状态变化时重新排列。 */
class Deck final : public Widget {
public:
  /**
   * 挂载面板和分隔条。
   * @param parent 座舱根节点
   */
  explicit Deck(Widget *parent);

  /** 计算当前布局和地图宿主范围。 */
  void layout_children() override;

  /**
   * 从菜单进入新布局。
   * @param panel 选中面板
   * @param mode 目标模式
   */
  void select(Panel panel, Mode mode);

  /** 将应用放到左侧宽卡片，保留车辆信息。 */
  void open_app(const AppEntry &entry);

  /** 关闭外部应用卡片，按用户上次排列恢复三分屏。 */
  void home();

  /**
   * 切换默认导航全屏与左侧车辆卡片布局。
   * @param split 是否进入左侧车辆卡片、右侧导航占两格的布局
   */
  void show_navigation(bool split);

  /** 推进播放进度；每秒由调度器调用，只在音乐卡片可见时生效。 */
  void tick();

  /** 清理三指手势回调。 */
  ~Deck() override;

  Property<std::string> app_title; // 非空时音乐槽承载用户选择的应用

  /** 显示音乐队列，必要时恢复三屏。 */
  void show_queue();

  Property<bool> menu;              // 布局弹层
  Property<Panel> selected {Garage}; // 弹层目标
  Property<std::string> hint;       // 分隔条拖动提示

private:
  /**
   * 释放应用卡片并切换到指定布局。关闭钮恢复原布局，主页键始终显示三屏。
   * @param target 退出应用后的布局
   */
  void close_app(Layout target);

  /**
   * 创建面板或分隔条拖柄。
   * @param panel 面板编号，分隔条用左侧槽号
   * @param divider 是否用于调整宽度
   */
  dsl::Create handle(int panel, bool divider);

  /**
   * 放置面板内容和拖柄。
   * @param panel 面板编号
   * @param content 面板控件
   */
  void mount_panel(Panel panel, dsl::Create content);

  /**
   * 根据拖动位移预览布局。
   * @param index 面板号或槽号
   * @param divider 是否正在拖动分隔条
   * @param delta 水平位移
   */
  void drag(int index, bool divider, float delta);

  /**
   * 在布局变化前冻结应用窗口，并盖住参与过渡的卡片。
   * @param layout 拖动时的当前布局或直接切换的目标布局
   */
  void cover_apps(const Layout &layout);

  /**
   * 直接切换布局，跳过重复选择。
   * @param target 目标布局
   */
  void switch_layout(Layout target);

  /**
   * 提交布局或回滚手势并播放吸附动画。
   * @param target 目标布局
   */
  void settle(Layout target);

  /**
   * 推进吸附动画。
   * @param progress 线性进度
   */
  void advance(float progress);

  /**
   * 同步卡片边缘和控件安全区，应用本身铺到常驻栏下方。
   * @param expansion 从分屏到全屏的展开比例
   */
  void set_expansion(float expansion);

  /**
   * 推进换位时其他卡片的弹性滑移动画。
   * @param progress 线性进度
   */
  void slide_advance(float progress);

  Vehicle *vehicle_ = nullptr;
  CardCover *map_cover_ = nullptr; // 导航图标与遮罩，位于地图设置按钮上方
#ifdef __ANDROID__
  DisplayCard *map_card_ = nullptr;
  Property<float> map_expansion_ { 0.f }; // 全屏地图延伸到上下栏底下的比例
  Widget *map_settings_ = nullptr; // 首页齿轮在托管窗口上方，由桌面处理触摸
  DisplayCard *app_card_ = nullptr;
  CardCover *app_cover_ = nullptr; // 当前分屏应用的过渡遮罩
  Widget *app_close_ = nullptr;
  float opening_width_ = 0; // 点选应用后按最终宽度启动，动画期间不转发触摸
#endif
  Property<AppState> &app_state_ = apps().state;                // 分屏应用的出画状态
  Property<yuri::graphics::ImagePtr> app_icon_;          // 收到应用首帧
  std::optional<Split> before_app_;                      // 应用打开前的布局，含收起卡片的顺序
  Navigation *navigation_ = nullptr;                              // 地图入口
  Music *music_ = nullptr;                                        // 音乐面板
  std::array<Border *, 3> cards_ {};                               // 面板外框
  std::array<Widget *, 3> grips_ {};                               // 顶部三点触控区
  std::array<Widget *, 2> dividers_ {};                           // 可拖动分隔条
  PerformanceMonitor *monitor_ = nullptr;
  Scheduler::Handle clock_;                                   // 播放进度的每秒刷新
  Split split_;                                                   // 布局状态
  Layout pending_;                                                // 松手时的目标
  Frames frames_ = split_.current().frames();                       // 当前画面
  Frames origin_ {};                                              // 动画起点
  std::optional<Panel> moving_;                                   // 抬起的面板
  float progress_ = 1;                                            // 回弹进度
  float expansion_ = 0.f;                                         // 当前延伸到常驻栏下方的比例
  float origin_expansion_ = 0.f;                                  // 允许连续切换从当前画面开始
  bool dragging_ = false;                                         // 正在预览
  bool apps_frozen_ = false; // 从拖动或点选布局到吸附结束，冻结应用几何
  std::shared_ptr<bool> life_ = std::make_shared<bool>(true);     // 手势回调存活标记
  std::optional<Frames> drag_target_;                             // 换位时其他卡片的目标位置
  Frames slide_from_ {};                                          // 换位滑移动画起点
  Frames slide_to_ {};                                            // 换位滑移动画终点
  bool pending_queue_ = false;                                    // 恢复三屏后再锚定队列
};

} // namespace deepal

namespace deepal {

/**
 * 比较除拖动卡片外其他卡片的位置和宽度。
 * @param left 上一目标
 * @param right 新目标
 * @param skip 正在拖动的卡片
 */
bool same_panel_frames(const Frames &left, const Frames &right, const Panel skip) {
  for (const auto panel : {Garage, Map, Player}) {
    if (panel == skip) continue;
    if (left[panel].left != right[panel].left || left[panel].width != right[panel].width) return false;
  }
  return true;
}

Deck::Deck(Widget *parent) : Widget(parent) {
  mount_panel(Garage, dsl::Component<Vehicle>().ref(vehicle_).take());
#ifdef __ANDROID__
  // 原生触摸先于控件树分发，按实际布局把浮动控件和分隔条留给桌面。
  const auto overlay_hit = [this](Panel panel) {
    return [this, panel](float x, float y) {
      // 原生触摸不经过控件树，设置页覆盖分屏时也要遵守分屏的交互状态。
      if (!enabled() || !visible()) {
        return true;
      }
      const float deck_y = y + cards_[panel]->y();
      if (deck_y < 0.f || deck_y >= height()) {
        return true;
      }
      if (monitor_->accepts_hit(x + cards_[panel]->x(), deck_y)) {
        return true;
      }
      if (grips_[panel]->accepts_hit(x, y))
        return true;
      if ((panel == Map ? map_cover_ : app_cover_)->active()) {
        return true;
      }
      if (panel == Map && map_settings_->accepts_hit(x, y)) {
        return true;
      }
      // 地图首页顶部留白也能换位，左右各留出 16 + 88 的搜索与设置热区。
      if (
        panel == Map && split_.current().panels.size() > 1 && map().home_visible.get() && y < 104
        && x >= 104 && x < cards_[Map]->width() - 104
      ) {
        return true;
      }
      if (panel == Player && app_close_->accepts_hit(x, y))
        return true;
      return std::ranges::any_of(dividers_, [&](const Widget *divider) {
        return divider->visible() && divider->accepts_hit(x + cards_[panel]->x(), deck_y);
      });
    };
  };
  mount_panel(
    Map,
    dsl::Layers()(
      dsl::Component<Navigation>().ref(navigation_),
      dsl::Component<DisplayCard>(0, overlay_hit(Map)).ref(map_card_),
      // 高德可独立于桌面切换日夜。仅为常驻栏衬底，避免深色图标落在深色地图上。
      gradient(0xfaf5f8fdu, 0xdff5f8fdu, 0xfa111925u, 0xdf111925u)
        .height(kTopBarHeight)
        .valignment(layout::VerticalAlignment::Top)
        .visible(map_expansion_ > 0.f)
        .opacity(map_expansion_),
      gradient(0xdff5f8fdu, 0xfaf5f8fdu, 0xdf111925u, 0xfa111925u)
        .height(kDockHeight)
        .valignment(layout::VerticalAlignment::Bottom)
        .visible(map_expansion_ > 0.f)
        .opacity(map_expansion_),
      map_settings_button()
        .ref(map_settings_)
        .visible(combine(
          map().embedded,
          map().home_visible,
          [](const bool embedded, const bool home) {
            return embedded && home;
          }
        )),
      dsl::Component<CardCover>().ref(map_cover_)
    )
      .take()
  );
  const auto active = app_title.map([](const std::string &title) { return !title.empty(); });
  const auto message = app_state_.map([](const AppState state) {
    return std::string(state == AppState::External ? "此应用无法在分屏中显示" : "正在打开…");
  });
  mount_panel(
    Player,
    dsl::Layers()(
      dsl::Component<Music>().ref(music_).visible(!active),
      dsl::Border().visible(active).background(style::surface())(
        dsl::VBox(18).width(680).center().visible(app_state_ != AppState::Visible)(
          dsl::Image().source(app_icon_).fixed_size(136, 136).hcenter(),
          label(app_title, style::kTitle, style::kInk, style::kInkDark, true).height(68),
          label(message, 30, style::kSecondary, style::kSecondaryDark).height(54),
          tap(
            [] {
              if (!apps().launch()) {
                shell().notify("无法打开应用");
              }
            },
            dsl::Border()
              .background(style::kPrimary)
              .radius(48)(label("独立打开", 32, 0xffffffff, 0xffffffff, true)),
            48.f
          )
            .fixed_size(328, 96)
            .hcenter()
            .visible(app_state_ == AppState::External)
        )
      ),
      dsl::Component<DisplayCard>(1, overlay_hit(Player)).ref(app_card_).visible(active),
      tap(
        [this] {
          if (before_app_) {
            close_app(before_app_->current());
          }
        },
        icon("close", 38, style::kInk, style::kInkDark).center(),
        44.f
      )
        .fixed_size(style::kHit, style::kHit)
        .ref(app_close_)
        .align(layout::Alignment::TopRight)
        .margin(layout::Insets(0, 4, 18, 0))
        .visible(active),
      dsl::Component<CardCover>().ref(app_cover_).visible(active)
    )
      .take()
  );
#else
  mount_panel(
    Map,
    dsl::Layers()(
      dsl::Component<Navigation>().ref(navigation_), dsl::Component<CardCover>().ref(map_cover_)
    )
      .take()
  );
  mount_panel(Player, dsl::Component<Music>().ref(music_).take());
#endif
  for (int slot = 0; slot < 2; ++slot) dividers_[slot] = dsl::mount_into(*this, handle(slot, true));
  dsl::mount_into(*this, dsl::Component<PerformanceMonitor>().ref(monitor_));
  bind(menu, [this](bool) { mark_layout_dirty(); });
  bind(shell().modal, [this](bool) { mark_layout_dirty(); });
  bind(appearance().dark, [this](bool) {
    set_expansion(expansion_);
  });
  // 系统地图接管画面时隐藏启动入口；由平台上报驱动，不再轮询。
  bind(map().embedded, [this](const bool embedded) {
    navigation_->set_embedded(embedded);
#ifdef __ANDROID__
    if (map_card_) {
      map_card_->set_embedded(embedded);
    }
#endif
  });
  // 播放进度不是平台状态，由界面按秒推进；这是分屏区唯一的周期任务。
  clock_ = scheduler().every(kClockTick, [this] {
    tick();
  });
#ifdef __ANDROID__
  set_three_finger_swipe([this, life = std::weak_ptr(life_)](const int direction) {
    yuri::ui::dispatcher.post([this, life, direction] {
      if (!life.expired()) show_navigation(direction < 0);
    });
  });
#endif
}

Deck::~Deck() {
#ifdef __ANDROID__
  life_.reset();
  set_three_finger_swipe({});
#endif
}

dsl::Create Deck::handle(const int index, const bool divider) {
  return dsl::Component<DragHandle>(10.f)
    .configure([divider](DragHandle &grip) {
      if (!divider) {
        dsl::Layers()(
          dsl::Border().background(tone(0x256184b0, 0x25aecdf7)).radius(30).fixed_size(88, 60).center()
            .visible(grip.active),
          icon("more", 44, style::kSecondary, style::kSecondaryDark).center()
        ).mount(&grip);
      } else {
        dsl::Layers()(
          dsl::Border().background(tone(0xff7f91a9, 0xff8194ad)).radius(4).fixed_size(8, 116).center(),
          dsl::Border().background(tone(0xff2173ed, 0xff77baff)).radius(4).fixed_size(8, 175).center().visible(grip.active)
        ).mount(&grip);
      }
    })
    .on<&DragHandle::clicked>([this, index, divider] {
      click_sound();
      selected = divider ? split_.current().panels.at(index) : static_cast<Panel>(index);
      menu = true;
    })
    .on<&DragHandle::pressed>([divider] {
      if (!divider) guard_system_bar(true);
    })
    .on<&DragHandle::released>([divider] {
      if (!divider) guard_system_bar(false);
    })
    .on<&DragHandle::dragged>([this, index, divider](const float delta) { drag(index, divider, delta); })
    .on<&DragHandle::finished>([this](const bool cancel) {
      if (dragging_) settle(cancel ? split_.current() : pending_);
    }).take();
}

void Deck::mount_panel(const Panel panel, dsl::Create content) {
  dsl::mount_into(*this, dsl::Border().radius(kCardRadius).clip_content().ref(cards_[panel])(
    dsl::Component<DragHandle>(10.f)
      .configure([this, panel, content = std::move(content)](DragHandle &surface) mutable {
        surface.set_activation_height(104);
        dsl::Layers()(
          std::move(content),
          dsl::Layers().ref(grips_[panel]).fixed_size(168, style::kHit).align(layout::Alignment::TopCenter)(handle(panel, false))
        ).mount(&surface);
      })
      .on<&DragHandle::pressed>([] { guard_system_bar(true); })
      .on<&DragHandle::released>([] { guard_system_bar(false); })
      .on<&DragHandle::dragged>([this, panel](const float delta) { drag(panel, false, delta); })
      .on<&DragHandle::finished>([this](const bool cancel) {
        if (dragging_) settle(cancel ? split_.current() : pending_);
      })
  ));
}

void Deck::drag(const int index, const bool divider, const float delta) {
  const auto &panels = split_.current().panels;
  if (panels.size() < 2 || progress_ < 1) return;
  if (divider) {
    if (index + 1 >= static_cast<int>(panels.size())) return;
    pending_ = split_.resize(index, delta, frames_);
    constexpr std::string_view kHints[] = {"三分屏", "2 : 1", "1 : 2", "全屏"};
    hint = std::string(kHints[static_cast<int>(pending_.mode)]);
  } else {
    const auto panel = static_cast<Panel>(index);
    const auto found = std::ranges::find(panels, panel);
    if (found == panels.end()) return;
    if (!moving_) {
      moving_ = panel;
      drag_target_.reset();
      const auto position = std::ranges::find(children_, cards_[panel]);
      std::rotate(position, position + 1, children_.begin() + cards_.size());
      cards_[panel]->set_border(appearance().dark.get() ? 0xff77baff : 0xff2173ed, 5);
    }
    Frames target {};
    pending_ = split_.reorder(static_cast<int>(found - panels.begin()), delta, target);
    frames_[panel] = target[panel];
    if (!drag_target_) {
      drag_target_ = target;
    } else if (!same_panel_frames(*drag_target_, target, panel)) {
      drag_target_ = target;
      if (appearance().reduce_motion.get()) {
        animation_manager->cancel(this);
        frames_ = target;
      } else {
        // 被占位的卡片从当前位置弹向新槽位，拖动中的卡片继续紧跟手指。
        slide_from_ = frames_;
        slide_to_ = target;
        start_animation<&Deck::slide_advance>(0.f, 1.f, kSlideDuration, CubicBezier::Linear());
      }
    }
  }
  if (!dragging_) {
    cover_apps(split_.current());
  }
  dragging_ = true;
  mark_layout_dirty();
}

void Deck::cover_apps(const Layout &layout) {
  apps_frozen_ = true;
  // 从全屏恢复时，新加入的卡片尚不可见，须在首帧展开前盖住。
  const auto frames = layout.frames();
  if (frames[Map].width > 0) {
    map_cover_->hold(image("icons/mapApp"));
  }
#ifdef __ANDROID__
  if (before_app_ && frames[Player].width > 0) {
    app_cover_->hold(app_icon_.get());
  }
#endif
}

void Deck::switch_layout(Layout target) {
  const auto &current = split_.current();
  if (current.mode == target.mode && current.panels == target.panels) {
    return;
  }
  cover_apps(target);
  settle(std::move(target));
}

void Deck::select(const Panel panel, const Mode mode) {
  pending_queue_ = false;
  switch_layout(split_.select(panel, mode));
}

void Deck::open_app(const AppEntry &entry) {
  if (entry.component.empty() || !apps().select(entry.component)) {
    shell().notify("无法启动该应用，请重新打开全部应用");
    return;
  }
  if (!before_app_) {
    before_app_ = split_;
  }
#ifdef __ANDROID__
  app_cover_->clear();
  app_card_->clear();
#endif
  app_title = entry.label.empty() ? entry.component : entry.label;
  const auto png = apps().icon(entry.component);
  app_icon_ = png.empty() ? image("icons/apps") : yuri::graphics::Image::from_encoded(png);
  app_state_ = AppState::Waiting;
  pending_queue_ = false;
  settle({{Player, Garage}, Mode::WideLeft});
#ifdef __ANDROID__
  opening_width_ = split_.current().frames()[Player].width;
#endif
}

void Deck::home() {
  if (before_app_) {
    close_app(before_app_->select(Map, Mode::Triple));
  } else {
    select(Map, Mode::Triple);
  }
}

void Deck::close_app(Layout target) {
  apps().select("");
#ifdef __ANDROID__
  opening_width_ = 0;
  app_card_->clear();
  app_cover_->clear();
#endif
  app_title = std::string();
  app_icon_.set({});
  app_state_ = AppState::Waiting;
  before_app_.reset();
  switch_layout(std::move(target));
}

void Deck::show_navigation(const bool split) {
  if (before_app_ || menu.get() || shell().modal.get() || dragging_ || progress_ < 1) return;
  const auto panels = split ? std::vector {Garage, Map} : std::vector {Map};
  const auto mode = split ? Mode::WideRight : Mode::Full;
  switch_layout(Layout { panels, mode });
}

void Deck::show_queue() {
  if (cards_[Player]->visible()) {
    music_->show_queue();
  } else {
    select(Player, Mode::Triple);
    pending_queue_ = true;
  }
}

void Deck::tick() {
  // 应用卡片打开时音乐面板被替换，不推进演示播放时钟。
  if (!before_app_ && cards_[Player]->visible()) {
    music_->tick();
  }
}

void Deck::settle(Layout target) {
  dragging_ = false;
  hint = std::string();
  animation_manager->cancel(this);
  origin_ = frames_;
  origin_expansion_ = expansion_;
  // 按提交的布局触发一次定位。同尺寸换位也要处理，短拖复位和取消则保留当前视野。
  const auto &current = split_.current();
  if (
    (target.mode != current.mode || target.panels != current.panels)
    && std::ranges::find(target.panels, Map) != target.panels.end()
  ) {
#ifdef __ANDROID__
    map_card_->request_location();
#elif defined(_WIN32)
    navigation_->request_location();
#endif
  }
  split_.commit(std::move(target));
  drag_target_.reset();
  if (moving_) {
    cards_[*moving_]->set_border(appearance().dark.get() ? 0x1fc9eaff : 0x86ffffff, 2);
  }
  if (appearance().reduce_motion.get()) {
    return advance(1.f);
  }
  advance(0);
  start_animation<&Deck::advance>(0.f, 1.f, kSettleDuration, CubicBezier::Linear());
}

void Deck::advance(const float progress) {
  progress_ = progress;
  const auto &layout = split_.current();
  const bool full = layout.mode == Mode::Full;
  frames_ = layout.frames();
  // 进出全屏不能越过屏幕边缘再弹回，否则图标和背景会在出画前反向移动。
  const auto blend =
    progress >= 1.f                 ? 1.f :
    full || origin_expansion_ > 0.f ? CubicBezier(.2f, .8f, .25f, 1.f).solve(progress) :
                                      CubicBezier(.2f, 1.34f, .34f, 1.f).solve(progress);
  const float expansion = std::lerp(origin_expansion_, full ? 1.f : 0.f, blend);
  if (expansion != expansion_) {
    set_expansion(expansion);
  }
  if (progress >= 1) {
    moving_.reset();
    apps_frozen_ = false;
  } else {
    for (const auto panel : layout.panels) {
      auto &frame = frames_[panel];
      const auto &origin = origin_[panel];
      if (origin.width <= 0.f && full && origin_expansion_ == 1.f) {
        continue;
      }
      frame.width = std::lerp(origin.width, frame.width, blend);
      if (origin.width > 0.f) {
        frame.left = std::lerp(origin.left, frame.left, blend);
      } else if (full) {
        frame.left = (kDesignWidth - frame.width) / 2.f;
      }
    }
  }
  mark_layout_dirty();
}

void Deck::set_expansion(const float expansion) {
  expansion_ = expansion;
  const float top = kTopBarHeight * expansion;
  const float bottom = kDockHeight * expansion;
  const auto border = appearance().dark.get() ? 0x1fc9eaffu : 0x86ffffffu;
  for (const auto panel : { Garage, Map, Player }) {
    cards_[panel]->set_radius(kCardRadius * (1.f - expansion));
    cards_[panel]->set_border(border, 2.f * (1.f - expansion));
    grips_[panel]->set_margin(layout::Insets(0, top, 0, 0));
  }
  const layout::Insets bars(0, top, 0, bottom);
  vehicle_->set_margin(bars);
  navigation_->set_margin(bars);
  music_->set_margin(bars);
#ifdef __ANDROID__
  map_expansion_ = expansion;
  map_settings_->set_margin(layout::Insets(0, top + 16, 16, 0));
  app_close_->set_margin(layout::Insets(0, top + 4, 18, 0));
#endif
}

void Deck::slide_advance(const float progress) {
  if (!moving_) return;
  const float blend = CubicBezier(.2f, 1.34f, .34f, 1.f).solve(std::clamp(progress, 0.f, 1.f));
  for (const auto panel : {Garage, Map, Player}) {
    if (panel == *moving_) continue;
    frames_[panel].left = std::lerp(slide_from_[panel].left, slide_to_[panel].left, blend);
    frames_[panel].width = std::lerp(slide_from_[panel].width, slide_to_[panel].width, blend);
  }
  if (progress >= 1.f && drag_target_) {
    for (const auto panel : {Garage, Map, Player}) {
      if (panel != *moving_) frames_[panel] = (*drag_target_)[panel];
    }
  }
  mark_layout_dirty();
}

void Deck::layout_children() {
  const auto &panels = split_.current().panels;
  const float top = -kTopBarHeight * expansion_;
  const float card_height = height() + (kTopBarHeight + kDockHeight) * expansion_;
  for (const auto panel : {Garage, Map, Player}) {
    auto *const card = cards_[panel];
    const auto frame = frames_[panel];
    const bool lifted = moving_ == panel;
    const float scale =
      !lifted          ? 1.f :
      dragging_        ? .956f :
      progress_ < .53f ? std::lerp(.956f, 1.017f, progress_ / .53f) :
      progress_ < .78f ? std::lerp(1.017f, .995f, (progress_ - .53f) / .25f) :
                         std::lerp(.995f, 1.f, (progress_ - .78f) / .22f);
    card->set_visible(frame.width >= 1 || (lifted && dragging_));
    card->set_visual_scale(scale);
    // 位置变化只更新命中和绘制，尺寸变化才重新排列卡片子树。
    const float width = std::max(0.f, frame.width);
    if (card->width() != width || card->height() != card_height) {
      card->apply_layout_geometry(Rect::make_wh(width, card_height));
    }
    card->move(frame.left, lifted && dragging_ ? -8.f : top);
  }
  for (std::size_t slot = 0; slot < dividers_.size(); ++slot) {
    auto *const divider = dividers_[slot];
    divider->set_visible(!moving_ && slot + 1 < panels.size());
    if (!divider->visible()) continue;
    if (divider->width() != 60 || divider->height() != 256) divider->resize(60, 256);
    divider->move(frames_[panels[slot + 1]].left - 42, (height() - 256) / 2);
  }
  if (monitor_->visible()) monitor_->place(monitor_->x(), monitor_->y());
  Widget::layout_children();
  if (progress_ >= 1 && std::exchange(pending_queue_, false)) music_->show_queue();
#ifdef __ANDROID__
  const auto scale = render_scale(*this);
  const auto pixels = [scale](const float value) { return static_cast<int>(std::round(value * scale)); };
  const bool settled = !dragging_ && progress_ >= 1 && !menu.get() && !shell().modal.get();
  const auto place =
    [&](
      DisplayCard *const card, CardCover *const cover, const Frame frame, const float opening = 0.f
    ) {
      card->place(
        pixels(x() + frame.left),
        pixels(y() + top),
        pixels(frame.width),
        pixels(card_height),
        settled,
        pixels(opening),
        apps_frozen_
      );
      if (settled && frame.width < 1.f) {
        cover->clear();
      } else if (card == map_card_ && card->is_waiting_for_map() && !cover->active()) {
        cover->hold(image("icons/mapApp"));
      } else if (settled && card->is_presented()) {
        cover->reveal();
      }
    };
  if (settled || dragging_) opening_width_ = 0;
  if (before_app_) {
    place(app_card_, app_cover_, frames_[Player], opening_width_);
  }
  place(map_card_, map_cover_, frames_[Map]);
  map_cover_->set_loading(frames_[Map].width >= 1.f && map_card_->is_loading_map());
#else
  if (!apps_frozen_ && progress_ >= 1.f) {
    if (cards_[Map]->visible()) {
      map_cover_->reveal();
    } else {
      map_cover_->clear();
    }
  }
#endif
}

} // namespace deepal
