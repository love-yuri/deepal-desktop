export module deepal.sheets;

import std;
import yuri.core;
import yuri.platform;
import yuri.ui;
import yuri.graphics;
import deepal.controls;
import deepal.bar_state;
import deepal.vehicle_data;
import deepal.climate;
import deepal.app_host;

using namespace yuri::ui;
using yuri::graphics::Color;
using yuri::graphics::ImagePtr;
using yuri::graphics::Paint;
using yuri::platform::MouseButton;
using layout::Alignment;

export namespace deepal {

/** 常驻栏共用的模态面板。数据只取自平台快照，控制和状态显示相互独立。 */
class ControlSheets final : public Widget {
public:
  explicit ControlSheets(Widget *parent);

private:
  dsl::Create apps();
  dsl::Create climate();
  dsl::Create diagnostics();
};

} // namespace deepal

namespace deepal {

constexpr int kAppColumns = 6;                    // 应用网格列数
constexpr int kAppRows = 3;                       // 应用网格行数
constexpr int kAppPageSize = kAppColumns * kAppRows; // 每页应用格子数
constexpr float kAppGap = 14.f;                   // 应用格子间距
constexpr float kDotSlot = 88.f;                  // 每个页码圆点的触控宽度
constexpr float kDotRadius = 8.f;                 // 未选中圆点半径

/** 后台加载目录的代次与控件存活标记。 */
struct AppLoadState {
  std::atomic<bool> alive {true};          // 控件是否仍存活
  std::atomic<unsigned> generation {0};    // 当前加载代次，变化后丢弃旧结果
};

class AppsPager;

/** 应用格子：点击启动应用；按下不拦截，交给分页器跟进横向拖动。 */
class AppCell final : public yuri::ui::components::Button {
public:
  /**
   * 创建应用格子。
   * @param index 应用在目录中的下标
   * @param text 显示名称
   * @param icon 初始图标，空指针表示占位格子
   * @param pager 所属分页器
   * @param parent 父控件
   */
  AppCell(std::size_t index, std::string text, ImagePtr icon, AppsPager *pager, Widget *parent);

  /** 更新应用图标。 */
  void set_icon(ImagePtr icon);

protected:
  /** 保留按钮按下外观，但不拦截事件，让分页器也能收到这次按下。 */
  bool on_mouse_press(MouseButton button, float x, float y) override;

  /** 手势被分页器判定为拖动时不触发点击，否则按普通点击处理。 */
  bool on_mouse_release(MouseButton button, float x, float y) override;

private:
  std::size_t index_;       // 应用在目录中的下标
  AppsPager *pager_;        // 所属分页器
  Property<ImagePtr> icon_; // 图标来源
};

/** 应用分页区域：横向拖动、惯性切页和每页应用网格。 */
class AppsPager final : public MouseWidget {
public:
  /** 创建空分页器。 */
  explicit AppsPager(Widget *parent);

  /** 取消分页动画。 */
  ~AppsPager() override;

  /**
   * 按新的应用目录重建页面与占位格子。
   * @param catalog 当前可启动的应用
   */
  void build(const std::vector<AppEntry> &catalog);

  /**
   * 更新指定应用的图标。
   * @param index 应用在目录中的下标
   * @param icon 解码后的图标
   */
  void set_icon(std::size_t index, ImagePtr icon);

  /**
   * 设置点击应用后的回调。
   * @param launch 接收应用下标并打开
   */
  void set_launch(std::function<void(std::size_t)> launch);

  /**
   * 设置切到目标页后的回调。
   * @param changed 接收新的页下标
   */
  void set_page_changed(std::function<void(int)> changed);

  /**
   * 切换到指定页。
   * @param page 目标页下标
   */
  void go_to(int page);

  /** 本次按压是否已进入横向拖动。 */
  [[nodiscard]] bool is_dragging() const noexcept {
    return dragging_;
  }

  /** 获取页数量。 */
  [[nodiscard]] int page_count() const noexcept;

  /** 获取当前页下标。 */
  [[nodiscard]] int current_page() const noexcept;

  /** 按分页位置摆放页面并布局应用格子。 */
  void layout_children() override;

  /**
   * 裁剪并绘制相邻页面。
   * @param canvas 目标画布
   */
  void render(yuri::graphics::Canvas *canvas) override;

protected:
  /** 按压立即停住正在进行的吸附；分页器在整个区域接收按下。 */
  bool on_mouse_press(MouseButton button, float x, float y) override;

  /** 水平移动超过阈值后独占指针并开始拖动。 */
  bool on_mouse_move(float x, float y) override;

  /** 松手并按速度惯性吸附到目标页。 */
  bool on_mouse_release(MouseButton button, float x, float y) override;

  /** 取消按压时结束拖动或吸附并回到当前页。 */
  void on_mouse_cancel(MouseButton button) override;

private:
  friend class AppCell;

  /**
   * 点击有效应用后交给外部打开。
   * @param index 应用在目录中的下标
   */
  void activate(std::size_t index);

  /**
   * 按目标页启动惯性吸附动画。
   * @param target 目标位置，单位为页
   */
  void advance_to(float target);

  /**
   * 按最新指针位置更新拖动显示。
   * @param x 分页器内的横坐标
   */
  void drag_to(float x);

  /**
   * 平移已布局的网格，保留格子尺寸和触摸命中位置。
   * @param position 目标位置，单位为页
   */
  void set_position(float position);

  /** 只移动页面，命中检测和绘制共用页面坐标。 */
  void position_pages();

  /** 推进吸附动画。 */
  void advance_position(float position);

  /**
   * 计算橡皮筋边界阻力后的显示位置。
   * @param raw 未加阻力的原始位置
   */
  [[nodiscard]] float resisted(float raw) const noexcept;

  std::vector<Widget *> pages_;             // 每页的应用网格容器
  std::vector<AppCell *> cells_;            // 按页排列的应用格子和占位格子
  std::function<void(std::size_t)> launch_; // 点击应用回调
  std::function<void(int)> page_changed_;   // 页码变化回调
  std::size_t catalog_size_ = 0;            // 实际应用数量
  int current_ = 0;                         // 当前页下标
  float position_ = 0.f;                    // 当前显示位置，单位为页
  float drag_raw_ = 0.f;                    // 未加阻力的拖动位置
  float press_x_ = 0.f;                     // 按下时的指针横坐标
  float drag_last_x_ = 0.f;                 // 上次指针横坐标
  float drag_velocity_ = 0.f;               // 最近拖动速度，单位页/秒
  std::chrono::steady_clock::time_point drag_time_ {}; // 上次采样时刻
  bool dragging_ = false;                   // 是否正在拖动
};

/** 页码圆点：每页一个点，选中项拉长为胶囊并弹性滑动。 */
class PageDots final : public MouseWidget {
public:
  /** 创建空页码条。 */
  explicit PageDots(Widget *parent);

  /** 取消圆点动画。 */
  ~PageDots() override;

  /**
   * 设置页数并重建圆点宽度。
   * @param count 总页数
   */
  void set_pages(int count);

  /**
   * 选中指定页。
   * @param active 页下标
   */
  void set_active(int active);

  /**
   * 设置点击圆点后的回调。
   * @param selected 接收目标页下标
   */
  void set_selected(std::function<void(int)> selected);

protected:
  /**
   * 绘制未选中的圆点和选中胶囊。
   * @param canvas 已切换到本地坐标的画布
   */
  void paint(yuri::graphics::Canvas *canvas) override;

  /** 记录按下的圆点。 */
  bool on_mouse_press(MouseButton button, float x, float y) override;

  /** 在同一圆点上松开时切换到该页。 */
  bool on_mouse_release(MouseButton button, float x, float y) override;

  /** 取消按压状态。 */
  void on_mouse_cancel(MouseButton button) override;

private:
  /** 推进圆点位置动画。 */
  void advance_marker(float position);

  int count_ = 0;                    // 总页数
  int active_ = 0;                   // 当前页下标
  int pressed_ = -1;                 // 按下的圆点下标
  float marker_ = 0.f;               // 选中胶囊的动画位置
  std::function<void(int)> selected_; // 点击圆点回调
};

/** 应用列表容器：异步加载目录与图标，并切换加载、列表和空状态。 */
class AppsPanel final : public Widget {
public:
  /** 创建应用列表容器。 */
  explicit AppsPanel(Widget *parent);

  /** 使后台结果失效。 */
  ~AppsPanel() override;

private:
  /** 页面显示状态。 */
  enum class State { Idle, Loading, Ready, Empty };

  /** 打开时在后台刷新应用目录。 */
  void start_load();

  /**
   * 接收后台列出的应用并重建界面。
   * @param generation 发起加载时的代次
   * @param catalog 新的应用目录
   */
  void on_catalog(unsigned generation, std::vector<AppEntry> catalog);

  /**
   * 在后台分批加载应用图标。
   * @param generation 当前加载代次
   * @param catalog 需要加载图标的目录
   */
  void start_icons(unsigned generation, const std::vector<AppEntry> &catalog);

  /**
   * 打开选中的应用。
   * @param index 应用在目录中的下标
   */
  void launch(std::size_t index);

  /** 根据状态切换三个视图。 */
  void apply_state();

  /**
   * 同步页码圆点。
   * @param page 当前页下标
   */
  void on_page_changed(int page);

  State state_ = State::Idle;          // 当前显示状态
  bool active_ = false;                // 是否正在显示全部应用
  bool icons_loaded_ = false;          // 当前目录图标是否加载完毕
  std::vector<AppEntry> catalog_;      // 最近一次读取的应用目录
  Widget *loading_ = nullptr;          // 加载提示层
  Widget *ready_ = nullptr;            // 分页区域
  Widget *empty_ = nullptr;            // 空状态层
  AppsPager *pager_ = nullptr;         // 应用分页器
  PageDots *dots_ = nullptr;           // 页码圆点
  std::shared_ptr<AppLoadState> load_; // 后台加载代次与存活标记
};

} // namespace deepal

namespace deepal {

ControlSheets::ControlSheets(Widget *parent) : Widget(parent) {
  const auto &sheet = bar_state().sheet;
  const auto title = sheet.map([](const Sheet current) {
    constexpr std::string_view kNames[] = {"通知", "驾驶员资料", "空调控制", "媒体音量", "蓝牙电话", "全部应用", "车辆调试"};
    return std::string(kNames[static_cast<int>(current)]);
  });
  const auto message = [](const Sheet current, const std::string_view text) {
    return label(text, 30).height(60).content_align(Alignment::CenterLeft).visible(bar_state().sheet == current);
  };
  const auto width = sheet.map([](const Sheet current) {
    if (current == Sheet::Apps) return 1680.f;
    if (current == Sheet::Debug || current == Sheet::Climate) return 1380.f;
    return 740.f;
  });
  dsl::Layers()(
    dsl::Border().width(width).center().radius(style::kSheetRadius).padding(48, 36).background(style::surface())(
      dsl::VBox(22)(
        dsl::HBox().height(88)(
          label(title, style::kTitle, style::kInk, style::kInkDark, true).content_align(Alignment::CenterLeft),
          close_button([] { desktop().command("@dismiss"); })
        ),
        message(Sheet::Notifications, "通知服务尚未接入"),
        message(Sheet::Profile, "驾驶员资料尚未接入"),
        message(Sheet::Phone, "请在全部应用中打开电话"),
        message(Sheet::Volume, "请使用车机音量键调节媒体音量"),
        diagnostics(), climate(), apps()
      )
    )
  ).mount(this);
}

/** 诊断面板与车辆卡片使用同一份采样结果。 */
dsl::Create ControlSheets::diagnostics() {
  const auto item = [](const std::string_view name, auto read) {
    return dsl::VBox(6).center()(
      label(name, style::kCaption, style::kSecondary, style::kSecondaryDark).height(38),
      label(desktop().vehicle.map(read), 38, style::kInk, style::kInkDark, true).height(58)
    );
  };
  const auto info = desktop().vehicle.map([](const VehicleData &v) {
    return "车况    " + (v.diagnostic.empty() ? std::string("等待车机服务") : v.diagnostic);
  });
  return dsl::VBox(16).visible(bar_state().sheet == Sheet::Debug)(
    dsl::Grid(5).spacing(16).height(112)(
      item("动力电池", [](const VehicleData &v) { return v.battery < 0 ? "--" : std::format("{}%", v.battery); }),
      item("剩余续航", [](const VehicleData &v) { return v.range_km < 0 ? "--" : std::format("{} km", v.range_km); }),
      item("挡位", [](const VehicleData &v) { return v.gear.empty() ? std::string("--") : v.gear; }),
      item("车外温度", [](const VehicleData &v) { return v.outside ? std::format("{}°C", *v.outside) : "--"; }),
      item("门锁 / 大灯", [](const VehicleData &v) {
        return std::format("{} / {}", v.locked < 0 ? "--" : v.locked ? "锁" : "解锁", v.lamps < 0 ? "--" : v.lamps ? "开" : "关");
      })
    ),
    label(info, style::kCaption, style::kSecondary, style::kSecondaryDark).height(46).content_align(Alignment::CenterLeft),
    dsl::Border().height(2).background(style::rule()),
    label("空调控制", 34, style::kInk, style::kInkDark, true).height(56).content_align(Alignment::CenterLeft)
  ).take();
}

/** 两个入口复用读回值与指令通道，不在本地切换状态。 */
dsl::Create ControlSheets::climate() {
  const auto &state = bar_state().climate;
  const auto stepper = [&](std::string_view key, std::string_view name, int ClimateData::*field) {
    const auto text = state.map([field](const ClimateData &data) {
      const auto value = data.*field;
      if (value < 0) return std::string("--");
      return field == &ClimateData::fan ? std::format("{} 档", value) : temperature(value);
    });
    const auto available = state.map([field](const ClimateData &data) { return data.*field >= 0; });
    const auto step = [key, &available](int direction) {
      return tap([key, direction] { bar_state().control(key, direction); },
        dsl::Border().fixed_size(76, 76).radius(38).center().background(style::surface())(
          icon(direction < 0 ? "minus" : "plus", 38, style::kLink, style::kLinkDark).center()
            .opacity(available.map([](bool ok) { return ok ? 1.f : .5f; }))), 47.f).fixed_size(94, 94).enabled(available);
    };
    return dsl::Border().padding(12)(
      dsl::VBox().center()(
        label(name, 26, style::kSecondary, style::kSecondaryDark).height(42),
        dsl::HBox(8).height(94)(step(-1), label(text, 38).font(desktop_font(38, true, false)).width(164), step(1))
      )
    );
  };
  const auto toggle = [&](std::string_view key, std::string_view name, int ClimateData::*field) {
    const auto text = state.map([field, name](const ClimateData &data) {
      if (data.*field < 0) return std::string(name);
      return std::format("{}   {}", name, data.*field ? "开" : "关");
    });
    const auto background = combine(state, desktop().dark, [field](const ClimateData &data, bool dark) {
      return data.*field == 1 ? style::kPrimary : dark ? 0x1ebec8deu : 0x1a516b8fu;
    });
    const auto ink = combine(state, desktop().dark, [field](const ClimateData &data, bool dark) {
      if (data.*field < 0) return dark ? style::kSecondaryDark : style::kSecondary;
      return data.*field == 1 ? 0xffffffffu : dark ? style::kInkDark : style::kInk;
    });
    return tap([key] { bar_state().control(key); }, dsl::Border().radius(50).background(background)(label(text, 28).color(ink)), 50.f)
      .enabled(state.map([field](const ClimateData &data) { return data.*field >= 0; }));
  };
  const auto info = state.map([](const ClimateData &v) {
    return "空调    " + (v.diagnostic.empty() ? std::string("等待读取车辆状态") : v.diagnostic);
  });
  const auto active = bar_state().sheet.map([](const Sheet s) { return s == Sheet::Climate || s == Sheet::Debug; });
  return dsl::VBox(20).visible(active)(
    dsl::Border().radius(32).background(style::fill()).height(184)(dsl::Grid(3).spacing(16)(
      stepper("driver", "主驾温度", &ClimateData::driver), stepper("fan", "风量", &ClimateData::fan),
      stepper("passenger", "副驾温度", &ClimateData::passenger)
    )),
    dsl::Grid(5).spacing(14).height(100)(
      toggle("power", "电源", &ClimateData::power), toggle("ac", "A/C", &ClimateData::ac),
      toggle("recirc", "内循环", &ClimateData::recirc), toggle("front", "前挡除霜", &ClimateData::front),
      toggle("rear", "后窗除霜", &ClimateData::rear)
    ),
    label(info, style::kCaption, style::kSecondary, style::kSecondaryDark).height(52).content_align(Alignment::CenterLeft)
  ).take();
}

dsl::Create ControlSheets::apps() {
  return dsl::Component<AppsPanel>()
    .visible(bar_state().sheet.map([](const Sheet current) { return current == Sheet::Apps; }))
    .take();
}

AppCell::AppCell(
  const std::size_t index,
  std::string text,
  ImagePtr icon,
  AppsPager *const pager,
  Widget *const parent
) : Button("", parent), index_(index), pager_(pager), icon_(std::move(icon)) {
  set_style(touch_style());
  set_layout(new layout::LayersLayout());
  // 与底栏入口一致的图标、字号和按压缩放；空白格子保留图标位置以维持网格行高。
  dsl::mount_into(*this, dsl::VBox(10).center()(
    dsl::Image().source(icon_).fixed_size(96.f, 96.f).center(),
    label(text, 26.f).font(desktop_font(26.f, false, false)).fixed_size(245.f, 42.f)
  ));
  connect(clicked, [this] { if (pager_ != nullptr) pager_->activate(index_); });
}

void AppCell::set_icon(ImagePtr icon) {
  icon_ = std::move(icon);
}

bool AppCell::on_mouse_press(const MouseButton button, const float x, const float y) {
  if (button != MouseButton::Left || !enabled()) return false;
  Button::on_mouse_press(button, x, y);
  // 不拦截按下：分页器也要收到这次按下，才能在整个分页区域跟随手指拖动。
  return false;
}

bool AppCell::on_mouse_release(const MouseButton button, const float x, const float y) {
  if (button != MouseButton::Left) return false;
  if (pager_ != nullptr && pager_->is_dragging()) {
    // 分页器接管了这次手势，松手由它吸附，不触发应用点击。
    update_visual_state();
    return true;
  }
  return Button::on_mouse_release(button, x, y);
}

AppsPager::AppsPager(Widget *parent) : MouseWidget(parent) {
}

AppsPager::~AppsPager() {
  animation_manager->cancel(this);
}

void AppsPager::build(const std::vector<AppEntry> &catalog) {
  animation_manager->cancel(this);
  if (has_mouse_grab()) release_mouse();
  for (auto *const page : pages_) remove_widget(page);
  pages_.clear();
  cells_.clear();
  catalog_size_ = catalog.size();
  current_ = 0;
  position_ = 0.f;
  dragging_ = false;
  drag_raw_ = 0.f;
  drag_velocity_ = 0.f;
  const int count = static_cast<int>((catalog.size() + static_cast<std::size_t>(kAppPageSize) - 1) / static_cast<std::size_t>(kAppPageSize));
  const auto placeholder = image("icons/apps");
  pages_.reserve(static_cast<std::size_t>(std::max(0, count)));
  cells_.reserve(static_cast<std::size_t>(std::max(0, count)) * static_cast<std::size_t>(kAppPageSize));
  for (int page_index = 0; page_index < count; ++page_index) {
    auto *const page = new Widget(this);
    page->set_layout(new layout::UniformGridLayout(kAppColumns, kAppGap));
    pages_.push_back(page);
    for (int slot = 0; slot < kAppPageSize; ++slot) {
      const std::size_t index = static_cast<std::size_t>(page_index * kAppPageSize + slot);
      std::string name;
      ImagePtr icon;
      if (index < catalog.size()) {
        const auto &entry = catalog[index];
        name = entry.label.empty() ? entry.component : entry.label;
        icon = placeholder;
      }
      cells_.push_back(new AppCell(index, std::move(name), std::move(icon), this, page));
    }
  }
  mark_layout_dirty();
}

void AppsPager::set_icon(const std::size_t index, ImagePtr icon) {
  if (index < catalog_size_ && index < cells_.size()) cells_[index]->set_icon(std::move(icon));
}

void AppsPager::set_launch(std::function<void(std::size_t)> launch) {
  launch_ = std::move(launch);
}

void AppsPager::set_page_changed(std::function<void(int)> changed) {
  page_changed_ = std::move(changed);
}

int AppsPager::page_count() const noexcept {
  return static_cast<int>(pages_.size());
}

int AppsPager::current_page() const noexcept {
  return current_;
}

void AppsPager::activate(const std::size_t index) {
  if (index >= catalog_size_ || !launch_) return;
  click_sound();
  launch_(index);
}

void AppsPager::go_to(const int page) {
  if (pages_.empty()) return;
  const int target_page = std::clamp(page, 0, static_cast<int>(pages_.size()) - 1);
  const bool changed = target_page != current_;
  current_ = target_page;
  if (changed && page_changed_) page_changed_(current_);
  advance_to(static_cast<float>(current_));
}

bool AppsPager::on_mouse_press(const MouseButton button, const float x, const float y) {
  (void)y;
  if (button != MouseButton::Left || pages_.empty() || !enabled()) return false;
  // 按下即停住正在进行的吸附，画面留在当前位置，不必等动画结束就能继续滑动。
  animation_manager->cancel(this);
  dragging_ = false;
  press_x_ = x;
  drag_last_x_ = x;
  drag_raw_ = position_;
  drag_velocity_ = 0.f;
  drag_time_ = std::chrono::steady_clock::now();
  return true;
}

bool AppsPager::on_mouse_move(const float x, const float y) {
  (void)y;
  if (pages_.empty() || !is_pressed(MouseButton::Left)) return false;
  if (!dragging_) {
    if (std::abs(x - press_x_) < 12.f) return true;
    dragging_ = true;
    // 拖动开始后独占指针，Android 不再把斜向滑动转成滚轮或按其它手指取消本次拖动。
    grab_mouse();
    drag_time_ = std::chrono::steady_clock::now();
  }
  drag_to(x);
  return true;
}

bool AppsPager::on_mouse_release(const MouseButton button, const float x, const float y) {
  (void)x;
  (void)y;
  if (button != MouseButton::Left || pages_.empty()) return false;
  const bool dragged = dragging_;
  dragging_ = false;
  if (has_mouse_grab()) release_mouse();
  const auto now = std::chrono::steady_clock::now();
  // 松手前已停顿则不带速度，避免旧速度让页面多翻一页。
  if (std::chrono::duration<float>(now - drag_time_).count() > 0.08f) drag_velocity_ = 0.f;
  const int last_page = static_cast<int>(pages_.size()) - 1;
  // 没有拖动时只按当前显示位置就近吸附（例如按下打断了吸附动画）；拖动时才计入惯性。
  const float projected = dragged ? drag_raw_ + drag_velocity_ * 0.32f : position_;
  const int target = std::clamp(static_cast<int>(std::lround(projected)), 0, last_page);
  const bool changed = target != current_;
  current_ = target;
  if (changed && page_changed_) page_changed_(current_);
  advance_to(static_cast<float>(current_));
  return true;
}

void AppsPager::on_mouse_cancel(const MouseButton button) {
  (void)button;
  if (dragging_ || has_mouse_grab()) {
    dragging_ = false;
    if (has_mouse_grab()) release_mouse();
  }
  if (!pages_.empty()) advance_to(static_cast<float>(current_));
}

void AppsPager::drag_to(const float x) {
  if (!dragging_ || pages_.empty()) return;
  const auto now = std::chrono::steady_clock::now();
  const float dt = std::chrono::duration<float>(now - drag_time_).count();
  const float dx = x - drag_last_x_;
  drag_last_x_ = x;
  drag_time_ = now;
  if (dt > 0.0005f) {
    // 负位移表示手指向左，内容向前翻页；平滑瞬时速度减少松手时的抖动。
    const float instant = -(dx / std::max(1.f, width_)) / dt;
    drag_velocity_ = std::clamp(drag_velocity_ * 0.6f + instant * 0.4f, -10.f, 10.f);
  }
  drag_raw_ -= dx / std::max(1.f, width_);
  set_position(resisted(drag_raw_));
}

float AppsPager::resisted(const float raw) const noexcept {
  const float last_page = static_cast<float>(std::max<std::size_t>(0, pages_.size() - 1));
  if (raw < 0.f) return raw * 0.35f;
  if (raw > last_page) return last_page + (raw - last_page) * 0.35f;
  return raw;
}

void AppsPager::set_position(const float position) {
  if (position_ == position) return;
  position_ = position;
  position_pages();
}

void AppsPager::position_pages() {
  const float page_width = std::max(1.f, width_);
  for (std::size_t index = 0; index < pages_.size(); ++index) {
    pages_[index]->move((static_cast<float>(index) - position_) * page_width, 0.f);
  }
}

void AppsPager::advance_position(const float position) {
  set_position(position);
}

void AppsPager::advance_to(const float target) {
  const float distance = std::abs(target - position_);
  if (distance <= 0.001f) {
    animation_manager->cancel(this);
    set_position(target);
    return;
  }
  animation_manager->cancel(this);
  if (desktop().reduce_motion) {
    set_position(target);
    return;
  }
  const float duration = std::clamp(220.f + 180.f * distance, 220.f, 460.f);
  start_animation<&AppsPager::advance_position>(position_, target, duration, animation::CubicBezier(.22f, 1.f, .36f, 1.f));
}

void AppsPager::layout_children() {
  const float page_width = std::max(1.f, width_);
  for (auto *const page : pages_) {
    // 先在原点定尺寸，避免浮点偏移引入微小宽度变化、触发网格重新测量。
    if (page->width() != page_width || page->height() != height_) {
      page->apply_layout_geometry(yuri::graphics::Rect::make_wh(page_width, height_));
    }
  }
  position_pages();
  Widget::layout_children();
}

void AppsPager::render(yuri::graphics::Canvas *const canvas) {
  if (pages_.empty()) return;
  canvas->save();
  canvas->translate(x_, y_);
  canvas->clip_rect(local_bounds());
  for (auto *const page : pages_) {
    if (page->x() < width_ && page->x() + page->width() > 0.f && page->visible()) page->render(canvas);
  }
  canvas->restore();
}

PageDots::PageDots(Widget *parent) : MouseWidget(parent) {
  set_preferred_size(0.f, kDotSlot);
}

PageDots::~PageDots() {
  animation_manager->cancel(this);
}

void PageDots::set_pages(const int count) {
  count_ = std::max(0, count);
  active_ = std::clamp(active_, 0, std::max(0, count_ - 1));
  marker_ = static_cast<float>(active_);
  pressed_ = -1;
  animation_manager->cancel(this);
  set_preferred_size(static_cast<float>(count_) * kDotSlot, kDotSlot);
  request_repaint();
}

void PageDots::set_active(const int active) {
  if (count_ <= 0) return;
  const int next = std::clamp(active, 0, count_ - 1);
  if (next == active_ && marker_ == static_cast<float>(next)) return;
  active_ = next;
  if (desktop().reduce_motion) {
    animation_manager->cancel(this);
    advance_marker(static_cast<float>(active_));
    return;
  }
  start_animation<&PageDots::advance_marker>(marker_, static_cast<float>(active_), 360.f, animation::CubicBezier(.2f, 1.34f, .34f, 1.f));
}

void PageDots::set_selected(std::function<void(int)> selected) {
  selected_ = std::move(selected);
}

void PageDots::advance_marker(const float position) {
  marker_ = position;
  request_repaint();
}

void PageDots::paint(yuri::graphics::Canvas *const canvas) {
  if (count_ <= 0) return;
  const bool dark = desktop().dark.get();
  Paint idle;
  idle.set_color(dark ? 0xff8194ad : 0xff6f8298);
  Paint active;
  active.set_color(dark ? 0xff77baff : 0xff115fcc);
  const float center_y = height() * 0.5f;
  for (int index = 0; index < count_; ++index) {
    const float center_x = static_cast<float>(index) * kDotSlot + kDotSlot * 0.5f;
    canvas->draw_circle(center_x, center_y, kDotRadius, idle);
  }
  const float marker_x = marker_ * kDotSlot + kDotSlot * 0.5f;
  canvas->draw_round_rect(
    yuri::graphics::Rect::make_xywh(marker_x - 24.f, center_y - kDotRadius, 48.f, kDotRadius * 2.f),
    kDotRadius, kDotRadius, active
  );
}

bool PageDots::on_mouse_press(const MouseButton button, const float x, const float y) {
  (void)y;
  if (button != MouseButton::Left || count_ <= 0) return false;
  const int index = static_cast<int>(std::floor(x / kDotSlot));
  if (index < 0 || index >= count_) return false;
  pressed_ = index;
  return true;
}

bool PageDots::on_mouse_release(const MouseButton button, const float x, const float y) {
  (void)y;
  if (button != MouseButton::Left) return false;
  const int pressed = std::exchange(pressed_, -1);
  if (pressed < 0) return true;
  const int index = static_cast<int>(std::floor(x / kDotSlot));
  if (index == pressed && selected_) {
    click_sound();
    selected_(index);
  }
  return true;
}

void PageDots::on_mouse_cancel(const MouseButton button) {
  (void)button;
  pressed_ = -1;
}

AppsPanel::AppsPanel(Widget *parent) : Widget(parent), load_(std::make_shared<AppLoadState>()) {
  set_preferred_height(684.f);
  set_layout(new layout::LayersLayout());
  loading_ = dsl::mount_into(*this, dsl::VBox(24).center()(
    icon("apps", 96.f, style::kInk, style::kInkDark).center(),
    label("正在加载应用…", style::kBody, style::kSecondary, style::kSecondaryDark).height(52.f)
  ));
  ready_ = dsl::mount_into(*this, dsl::VBox(20.f)(
    dsl::custom([this](Widget &parent) -> Widget * {
      pager_ = new AppsPager(&parent);
      pager_->set_launch([this](const std::size_t index) { launch(index); });
      pager_->set_page_changed([this](const int page) { on_page_changed(page); });
      return pager_;
    }).height(576.f),
    dsl::custom([this](Widget &parent) -> Widget * {
      dots_ = new PageDots(&parent);
      dots_->set_selected([this](const int page) { if (pager_ != nullptr) pager_->go_to(page); });
      return dots_;
    }).height(kDotSlot).halignment(layout::HorizontalAlignment::Center)
  ));
  empty_ = dsl::mount_into(*this, dsl::VBox(24).center()(
    icon("apps", 96.f, style::kSecondary, style::kSecondaryDark).center(),
    label("没有可启动的应用", style::kBody, style::kSecondary, style::kSecondaryDark).height(52.f)
  ));
  apply_state();
  // 每次进入全部应用都先显示界面，再在后台刷新目录；旧结果按代次丢弃。
  const auto active = combine(desktop().modal, bar_state().sheet, [](const bool open, const Sheet sheet) {
    return open && sheet == Sheet::Apps;
  });
  bind(active, [this](const bool shown) {
         if (shown == active_) return;
         active_ = shown;
         if (shown) {
           start_load();
         } else {
           ++load_->generation;
         }
       });
}

AppsPanel::~AppsPanel() {
  load_->alive = false;
  ++load_->generation;
}

void AppsPanel::start_load() {
  const unsigned generation = ++load_->generation;
  if (state_ == State::Idle) {
    state_ = State::Loading;
    apply_state();
  }
  const std::weak_ptr<AppLoadState> weak = load_;
  // 后台只调用 JNI 查询；回到 UI 线程后再次核对代次与控件存活。
  yuri::thread_manager->post([this, weak, generation] {
    const auto state = weak.lock();
    if (!state || !state->alive.load() || state->generation.load() != generation) return;
    auto catalog = AppHost::list();
    dispatcher.post([this, weak, generation, catalog = std::move(catalog)]() mutable {
      const auto live = weak.lock();
      if (!live || !live->alive.load() || live->generation.load() != generation) return;
      on_catalog(generation, std::move(catalog));
    });
  });
}

void AppsPanel::on_catalog(const unsigned generation, std::vector<AppEntry> catalog) {
  const bool same = catalog.size() == catalog_.size()
    && std::ranges::equal(catalog, catalog_, [](const AppEntry &left, const AppEntry &right) {
         return left.label == right.label && left.component == right.component;
       });
  if (!same || state_ == State::Idle || state_ == State::Loading) {
    catalog_ = std::move(catalog);
    icons_loaded_ = false;
    if (catalog_.empty()) {
      state_ = State::Empty;
      pager_->build(catalog_);
      dots_->set_pages(0);
      apply_state();
      return;
    }
    state_ = State::Ready;
    pager_->build(catalog_);
    dots_->set_pages(pager_->page_count());
    dots_->set_active(pager_->current_page());
    apply_state();
    start_icons(generation, catalog_);
    return;
  }
  if (state_ == State::Ready && !icons_loaded_) start_icons(generation, catalog_);
}

void AppsPanel::start_icons(const unsigned generation, const std::vector<AppEntry> &catalog) {
  // 每行六个图标加载完就交回界面，先显示的应用不必等待整页图标。
  constexpr std::size_t kBatch = static_cast<std::size_t>(kAppColumns);
  const std::weak_ptr<AppLoadState> weak = load_;
  auto entries = catalog;
  yuri::thread_manager->post([this, weak, generation, entries = std::move(entries)]() mutable {
    for (std::size_t start = 0; start < entries.size(); start += kBatch) {
      const auto state = weak.lock();
      if (!state || !state->alive.load() || state->generation.load() != generation) return;
      std::vector<std::pair<std::size_t, ImagePtr>> loaded;
      const std::size_t end = std::min(entries.size(), start + kBatch);
      for (std::size_t index = start; index < end; ++index) {
        if (!state->alive.load() || state->generation.load() != generation) return;
        const auto png = AppHost::icon(entries[index].component);
        if (png.empty()) continue;
        if (auto image = yuri::graphics::Image::from_encoded(png)) {
          loaded.emplace_back(index, std::move(image));
        }
      }
      if (loaded.empty()) continue;
      dispatcher.post([this, weak, generation, loaded = std::move(loaded)]() mutable {
        const auto live = weak.lock();
        if (!live || !live->alive.load() || live->generation.load() != generation) return;
        for (auto &[index, icon] : loaded) pager_->set_icon(index, std::move(icon));
      });
    }
    dispatcher.post([this, weak, generation] {
      const auto live = weak.lock();
      if (!live || !live->alive.load() || live->generation.load() != generation) return;
      icons_loaded_ = true;
    });
  });
}

void AppsPanel::launch(const std::size_t index) {
  if (index >= catalog_.size()) return;
  const AppEntry entry = catalog_[index];
  desktop().command("@dismiss");
  if (desktop().open_app) desktop().open_app(entry);
}

void AppsPanel::apply_state() {
  if (loading_ != nullptr) loading_->set_visible(state_ == State::Loading);
  if (ready_ != nullptr) ready_->set_visible(state_ == State::Ready);
  if (empty_ != nullptr) empty_->set_visible(state_ == State::Empty);
}

void AppsPanel::on_page_changed(const int page) {
  if (dots_ != nullptr) dots_->set_active(page);
}

} // namespace deepal
