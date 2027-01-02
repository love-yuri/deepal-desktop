module;
#ifdef __ANDROID__
#include <android/input.h>
#include <android/surface_texture.h>
#include <android/surface_texture_jni.h>
#endif

export module deepal.services.display_card;

import std;
import yuri.core;
import yuri.ui;
import yuri.graphics;
#ifdef __ANDROID__
import yuri.platform.android;
#endif
import deepal.app.platform;
import deepal.app.scheduler;
import deepal.constants.style;
import deepal.controls;
import deepal.services.appearance;

namespace deepal {

using yuri::graphics::Image;
using yuri::graphics::ImagePtr;
using yuri::ui::Widget;

constexpr float kPlaceholderIconSize = 136.f;                   // 占位图标边长
constexpr yuri::graphics::Color kPlaceholderDay = 0xfff3f4f5u;  // 拖动占位淡色底
constexpr yuri::graphics::Color kPlaceholderDark = 0xff262e3eu; // 夜间拖动占位底色
constexpr float kRevealDuration = 180.f; // 吸附并完成出画后的淡出时长（毫秒）
constexpr auto kLoadingTick = std::chrono::milliseconds(100); // 八点转一圈用时 800 毫秒

/** 叠在应用及其浮动按钮之上、三点拖柄之下，独立于卡片的位移与回弹。 */
export class CardCover final : public Widget {
public:
  /**
   * 创建默认穿透的卡片遮罩。
   * @param parent 卡片内容层
   */
  explicit CardCover(Widget *parent);

  /**
   * 启动或开始拖动时，打断上一次淡出并立即遮住应用。
   * @param icon 当前应用图标
   */
  void hold(ImagePtr icon);

  /**
   * 仅在地图首次出画前显示加载提示。
   * @param loading 当前可见的地图是否正在启动
   */
  void set_loading(bool loading);

  /** 目标画面已就绪，每次遮盖只启动一次淡出。 */
  void reveal();

  /** 卡片收起或切换应用时丢弃旧图标和动画。 */
  void clear();

  /** @return 是否需要拦截应用输入 */
  [[nodiscard]] inline bool active() const noexcept {
    return opacity_ > 0.f;
  }

private:
  /**
   * 更新遮罩和图标的共同不透明度。
   * @param opacity 当前不透明度
   */
  void fade(float opacity);

  /**
   * 在卡片圆角裁剪内绘制底色与居中图标。
   * @param canvas 卡片局部画布
   */
  void paint(yuri::graphics::Canvas *canvas) override;

  ImagePtr icon_;       // 当前卡片的应用图标
  float opacity_ = 0.f; // 遮罩不透明度
  bool held_ = false;   // 正在拖动、吸附或等待应用完成绘制
  bool loading_ = false;   // 拖动和普通重排不显示加载动画
  int phase_ = 0;          // 当前高亮的圆点
  Scheduler::Handle tick_; // 只在加载动画可见时刷新
};

CardCover::CardCover(Widget *parent) : Widget(parent) {
  set_hit_test_mode(yuri::ui::HitTestMode::Ignore);
  bind(appearance().reduce_motion, [this](bool) {
    set_loading(loading_);
  });
}

void CardCover::hold(ImagePtr icon) {
  animation_manager->cancel(this);
  icon_ = std::move(icon);
  held_ = true;
  opacity_ = 1.f;
  set_hit_test_mode(yuri::ui::HitTestMode::Normal);
  request_repaint();
}

void CardCover::set_loading(const bool loading) {
  const bool animate = loading && !appearance().reduce_motion.get();
  if (loading_ == loading && tick_.pending() == animate) {
    return;
  }
  loading_ = loading;
  phase_ = 0;
  if (animate) {
    tick_ = scheduler().every(kLoadingTick, [this] {
      phase_ = (phase_ + 1) % 8;
      request_repaint();
    });
  } else {
    tick_.cancel();
  }
  request_repaint();
}

void CardCover::reveal() {
  if (!std::exchange(held_, false)) {
    return;
  }
  set_loading(false);
  if (appearance().reduce_motion.get()) {
    fade(0.f);
    return;
  }
  start_animation<&CardCover::fade>(
    1.f, 0.f, kRevealDuration, yuri::ui::animation::CubicBezier(.2f, 0.f, .2f, 1.f)
  );
}

void CardCover::clear() {
  if (active()) {
    set_loading(false);
    animation_manager->cancel(this);
    held_ = false;
    fade(0.f);
  }
}

void CardCover::fade(const float opacity) {
  opacity_ = opacity;
  if (!active()) {
    icon_.reset();
    set_hit_test_mode(yuri::ui::HitTestMode::Ignore);
  }
  request_repaint();
}

void CardCover::paint(yuri::graphics::Canvas *const canvas) {
  if (!active()) {
    return;
  }
  using yuri::graphics::Rect;
  yuri::graphics::Paint backdrop;
  const auto color = appearance().dark.get() ? kPlaceholderDark : kPlaceholderDay;
  backdrop.set_color(yuri::graphics::with_alpha_f(color, opacity_));
  canvas->draw_rect(Rect::make_wh(width(), height()), backdrop);
  const float side = std::min({ kPlaceholderIconSize, width() * .5f, height() * .5f })
                     * std::lerp(.92f, 1.f, opacity_);
  canvas->draw_image_rect(
    icon_, Rect::make_xywh((width() - side) / 2, (height() - side) / 2, side, side), opacity_
  );
  if (!loading_) {
    return;
  }
  // 图标保持原位。下沿留 32 px，八个直径 10 px 的圆点依次高亮。
  const float x = width() / 2;
  const float y = (height() + side) / 2 + 32.f + 26.f;
  const auto ink = appearance().dark.get() ? style::kSecondaryDark : style::kSecondary;
  const auto dot = [&](const float dx, const float dy, const float alpha) {
    backdrop.set_color(yuri::graphics::with_alpha_f(ink, alpha));
    canvas->draw_oval(Rect::make_xywh(x + dx - 5.f, y + dy - 5.f, 10.f, 10.f), backdrop);
  };
  if (appearance().reduce_motion.get()) {
    for (const float dx : { -21.f, 0.f, 21.f }) {
      dot(dx, 0.f, 1.f);
    }
    return;
  }
  constexpr float offsets[] = { 0.f, 15.f, 21.f, 15.f, 0.f, -15.f, -21.f, -15.f };
  for (int i = 0; i < 8; ++i) {
    dot(offsets[i], offsets[(i + 6) % 8], 1.f - .12f * ((phase_ + 8 - i) % 8));
  }
}

#ifdef __ANDROID__
using FrameResult = Image::External::Frame;

std::function<void(int)> swipe_callback; // 三指横向滑动回调：-1 向左，+1 向右

std::function<void(float)> pinch_callback; // 仅当桌面场景独占指针时观察双指间距

/**
 * 注册当前桌面拖动中的双指距离观察器，托管窗口的触摸不进入此接口。
 * @param callback 两指物理间距，空函数取消观察
 */
export void set_scene_pinch(std::function<void(float)> callback) {
  pinch_callback = std::move(callback);
}

/** 正在跟踪的三指横向滑动。 */
struct SwipeTrack {
  bool active = false; // 已接管本次触摸
  bool fired = false;  // 本次手势已触发切换
  float start_x = 0;   // 起始平均横坐标
  float start_y = 0;   // 起始平均纵坐标
  float scale = 1;     // 设计单位到物理像素
};

SwipeTrack swipe;

/** 缩放设计单位阈值。 */
constexpr float kSwipeThreshold = 96.f;

/**
 * 注册三指横向滑动回调。
 * @param callback 方向回调，空函数清除
 */
export void set_three_finger_swipe(std::function<void(int)> callback) {
  swipe_callback = std::move(callback);
}

/**
 * 计算所有指针的平均横坐标。
 * @param event 触摸事件
 * @param count 指针数量
 */
float average_x(const AInputEvent *event, const std::size_t count) {
  float sum = 0;
  for (std::size_t i = 0; i < count; ++i) sum += AMotionEvent_getX(event, i);
  return count > 0 ? sum / static_cast<float>(count) : 0.f;
}

/**
 * 计算所有指针的平均纵坐标。
 * @param event 触摸事件
 * @param count 指针数量
 */
float average_y(const AInputEvent *event, const std::size_t count) {
  float sum = 0;
  for (std::size_t i = 0; i < count; ++i) sum += AMotionEvent_getY(event, i);
  return count > 0 ? sum / static_cast<float>(count) : 0.f;
}

/** 原生线程独占的缓冲队列消费者。令牌隔离应用切换与上下文重建前的回调。 */
struct CardStream {
  std::shared_ptr<ASurfaceTexture> surface;
  jlong token = 0;
  std::array<float, 16> transform {};
  bool attached = false;
  bool pending = false;
  bool has_frame = false;
  bool probe = false;
  bool live = false;
  bool failed = false;

  /**
   * 仅发送首帧、低频采样及渲染错误，不传输像素。
   * @param status 非黑为 1，黑帧为 0，失败为 -1，上下文重建为 -2
   */
  void report(int status) {
    if (status < 0) failed = true;
    if (status == 1) live = true;
    const jvalue args[] = { { .j = token }, { .i = status } };
    invoke_host("cardSample", "(JI)Z", args);
  }

  /**
   * 在当前 EGL 上下文中消费最新一帧，静止时重用上次纹理。
   * @param texture 渲染器分配的外部纹理名
   * @param fresh 首次使用此上下文
   * @param matrix 输出纹理坐标变换
   */
  FrameResult acquire(unsigned texture, bool fresh, std::array<float, 16> &matrix) {
    if (failed) return FrameResult::Skip;
    if (fresh && attached) {
      report(-2);
      return FrameResult::Skip;
    }
    if (!texture || (!attached && ASurfaceTexture_attachToGLContext(surface.get(), texture) != 0)) {
      report(-1);
      return FrameResult::Skip;
    }
    attached = true;
    const bool update = std::exchange(pending, false);
    if (update) {
      if (ASurfaceTexture_updateTexImage(surface.get()) != 0) {
        report(-1);
        return FrameResult::Skip;
      }
      ASurfaceTexture_getTransformMatrix(surface.get(), transform.data());
      has_frame = true;
    }
    matrix = transform;
    if (probe && has_frame) {
      probe = false;
      return live ? FrameResult::DrawAndProbe : FrameResult::Probe;
    }
    return live ? FrameResult::Draw : FrameResult::Skip;
  }
};

/** 每个槽位只有一张卡片，所有控件指针只在原生事件循环线程使用。 */
export class DisplayCard final : public Widget {
public:
  /**
   * @param slot 导航为 0，选中的应用为 1
   * @param overlay_hit 用卡片内的设计坐标检查桌面控件
   * @param parent 卡片容器
   */
  DisplayCard(int slot, std::function<bool(float, float)> overlay_hit, Widget *parent)
    : Widget(parent), slot_(slot), overlay_hit_(std::move(overlay_hit)) {
    // 首帧就按托管窗口的真实位置布局，避免先闪出独立打开入口或先在左上角加载地图。
    if (slot == 0 && invoke_host("hasHostedMap", "()Z", nullptr)) {
      hosted_ = HostedState::Starting;
    }
    cards_[slot] = this;
    yuri::platform::android::touch_filter = route;
  }

  ~DisplayCard() override {
    cards_[slot_] = nullptr;
    if (!cards_[0] && !cards_[1]) {
      yuri::platform::android::touch_filter = {};
      capture_ = -1;
    }
  }

  /** @return 托管窗口正在启动、重建或等待底图出帧时为真 */
  [[nodiscard]] inline bool is_waiting_for_map() const noexcept {
    return hosted_ == HostedState::Starting || (hosted_ == HostedState::Live && !hosted_ready_);
  }

  /** @return 当前地图会话是否仍在等待第一幅底图 */
  [[nodiscard]] inline bool is_loading_map() const noexcept {
    return !map_loaded_ && is_waiting_for_map();
  }

  /** @return 托管地图是否刚收到拖动或缩放，包含松手后短暂的惯性出图 */
  [[nodiscard]] static bool map_in_motion() noexcept;

  /** @return 当前会话是否已呈现目标画面，或已退回桌面自己的入口 */
  [[nodiscard]] bool is_presented() const noexcept {
    if (!is_live()) {
      return hosted_ != HostedState::Starting;
    }
    if (is_hosted()) {
      return hosted_ready_ && submitted_layout_ == requested_layout_ && actual_rect_ == area_;
    }
    return view_size_ == std::array { area_[2], area_[3] };
  }

  /** 新布局到位时请求托管地图回到当前位置，窗口矩形相同也须等本次出画。 */
  void request_location() {
    ++requested_layout_;
  }

  /**
   * 桌面是否要求这张卡片接管画面：false 时露出下方的导航入口，true 时卡片始终保持不透明底色，
   * 只有已出画且收到窗口实际矩形后才擦出托管画面，避免中间状态透出桌面窗口下面的桌面图标。
   * @param value 当前嵌入状态
   */
  void set_embedded(const bool value) {
    if (embedded_ == value) return;
    embedded_ = value;
    if (on_screen_) {
      request_repaint();
    }
  }

  /** 清理上一应用画面，避免快速切换时显示旧内容。 */
  void clear() {
    stream_.reset();
    image_.reset();
    area_ = {};
    output_ = {};
    display_size_ = {};
    view_size_ = {};
    mark_layout_dirty();
    request_repaint();
  }

  /**
   * @param canvas 目标画布，继承父级的缩放、裁剪和不透明度
   */
  void render(yuri::graphics::Canvas *const canvas) override {
    if (frozen_) {
      return;
    }
    if (is_hosted()) {
      // 桌面已收回卡片（嵌入状态为 false）：让下面的导航入口显示出来。
      if (!embedded_) {
        return;
      }
      // 托管画面合成在窗口之下：把卡片区域连同 alpha 擦成 0，父级的圆角裁剪同时约束擦除范围。
      // 拖动回弹或窗口尺寸还没生效时，擦除范围可能超出托管窗口实际覆盖的区域而露出桌面，
      // 这里再与平台上报的窗口实际矩形求交；还没收到实际矩形时不擦除，只保留卡片底色。
      yuri::graphics::Paint backdrop;
      backdrop.set_color(appearance().dark.get() ? kPlaceholderDark : kPlaceholderDay);
      canvas->draw_rect(yuri::graphics::Rect::make_wh(width(), height()), backdrop);
      // 旧窗口可能还在另一侧。实际窗口裁剪只约束镂空，不能裁掉随后绘制的图标和拖柄。
      canvas->save();
      if (hosted_ == HostedState::Live && clip_to_actual(canvas)) {
        canvas->erase_round_rect(yuri::graphics::Rect::make_wh(width(), height()), 0.f);
      }
      canvas->restore();
      return;
    }
    if (!image_) {
      return;
    }
    const float scale_x = view_size_[0] > 0 && display_size_[0] > 0
      ? static_cast<float>(display_size_[0]) / static_cast<float>(view_size_[0])
      : 1.f;
    const float scale_y = view_size_[1] > 0 && display_size_[1] > 0
      ? static_cast<float>(display_size_[1]) / static_cast<float>(view_size_[1])
      : 1.f;
    canvas->draw_image_rect(image_, yuri::graphics::Rect::make_xywh(
      x(), y(), width() * scale_x, height() * scale_y));
  }

  /**
   * 布局不稳定时保留纹理和原分辨率，暂停接受新的手势。
   * @param left 内容物理横坐标
   * @param top 内容物理纵坐标
   * @param width 物理宽度
   * @param height 物理高度
   * @param enabled 布局已稳定且无模态遮罩
   * @param opening 用户已选择应用时的目标宽度，仅用于首次展开
   * @param frozen 拖动或吸附中，保持下层窗口的原始位置和尺寸
   */
  void place(
    const int left,
    const int top,
    const int width,
    const int height,
    const bool enabled,
    const int opening,
    const bool frozen
  ) {
    on_screen_ = width > 0 && height > 0;
    frozen_ = frozen;
    if (frozen_) {
      area_ = {};
      return;
    }
    const bool interactive = enabled && on_screen_;
    if (is_hosted()) {
      if (width <= 0 || height <= 0) {
        area_ = {};
        return;
      }
      // 托管窗口位置跟随卡片；尺寸只在布局稳定后提交，避免拖动换位或吸附动画中反复触发 resize。
      const bool has_size = hosted_size_[0] > 0 && hosted_size_[1] > 0;
      const bool resize = enabled || !has_size;
      const int output_width = resize ? width : hosted_size_[0];
      const int output_height = resize ? height : hosted_size_[1];
      const std::array<int, 5> next {
        left, top, output_width, output_height, static_cast<int>(interactive)
      };
      const auto layout_id = interactive ? requested_layout_ : submitted_layout_;
      if (next != hosted_rect_ || layout_id != submitted_layout_) {
        const jvalue args[] = { { .i = slot_ },         { .i = left },
                                { .i = top },           { .i = output_width },
                                { .i = output_height }, { .z = static_cast<jboolean>(interactive) },
                                { .j = layout_id } };
        if (!invoke_host("hostedPlace", "(IIIIIZJ)Z", args)) {
          return;
        }
        if (submitted_layout_ != layout_id) {
          submitted_layout_ = layout_id;
          hosted_ready_ = false;
        }
        hosted_rect_ = next;
        if (resize) {
          hosted_size_ = { output_width, output_height };
        }
      }
      area_ = interactive ? std::array { left, top, width, height } : std::array<int, 4> {};
      return;
    }
    const auto output_width = interactive ? width : opening;
    const auto next = output_width > 0 && height > 0 ? std::array { output_width, height, int(interactive) }
                                                      : std::array<int, 3> {};
    if (output_ != next) {
      area_ = {};
      const jvalue args[] = { { .i = slot_ }, { .i = next[0] }, { .i = next[1] },
                              { .z = static_cast<jboolean>(interactive) } };
      if (!invoke_host("placeCard", "(IIIZ)Z", args)) {
        return;
      }
      output_ = next;
    }
    area_ = interactive ? std::array { left, top, width, height } : std::array<int, 4> {};
  }

  /** 在原生事件线程接收当前槽位的纹理及帧通知。 */
  static void notify(int slot, jlong token, std::shared_ptr<ASurfaceTexture> surface, int event) {
    if (slot < 0 || slot >= 2) return;
    auto *card = cards_[slot];
    if (!card || card->is_hosted()) {
      return;
    }
    auto &stream = card->stream_;
    if (surface) {
      stream = std::make_shared<CardStream>(std::move(surface), token);
      card->image_ = Image::from_external(
        { [stream](auto texture, bool fresh, auto &matrix) {
           return stream->acquire(texture, fresh, matrix);
         },
          [stream](bool visible) {
            stream->report(visible ? 1 : 0);
          },
          [slot, stream] {
            auto *current = cards_[slot];
            if (current && current->stream_ == stream && current->on_screen_) current->request_repaint();
          } }
      );
    } else if (!stream || token != stream->token) {
      return;
    } else if (event == 0) {
      stream.reset();
      card->image_.reset();
      card->mark_layout_dirty();
    } else if (event == 1) {
      if (stream->pending) return;
      stream->pending = true;
    } else {
      stream->probe = true;
    }
    if (card->on_screen_) card->request_repaint();
  }

  /**
   * 平台上报托管窗口实际生效的像素矩形（桌面内容区坐标）。
   * @param slot 导航为 0
   * @param token 托管窗口会话编号
   * @param rect 窗口的左边、上边、宽度和高度
   * @param ready 窗口和底图均已完成尺寸切换
   * @param layout_id 已处理的布局编号
   */
  static void bounds(
    const int slot,
    const jlong token,
    const std::array<int, 4> &rect,
    const bool ready,
    const jlong layout_id
  ) {
    if (slot < 0 || slot >= 2) {
      return;
    }
    auto *card = cards_[slot];
    if (!card || card->hosted_ != HostedState::Live || token != card->hosted_token_
        || layout_id != card->submitted_layout_) {
      return;
    }
    if (card->actual_rect_ == rect && card->hosted_ready_ == ready) {
      return;
    }
    card->actual_rect_ = rect;
    card->hosted_ready_ = ready;
    card->map_loaded_ |= ready;
    if (card->on_screen_) {
      card->mark_layout_dirty();
      card->request_repaint();
    }
  }

  /**
   * 平台上报托管界面的会话状态；没有纹理，画面由系统合成在窗口之下。
   * @param slot 导航为 0
   * @param token 会话编号，隔离旧窗口的回调
   * @param state 0 结束或失败，1 窗口已出画，2 等待重建
   */
  static void hosted(const int slot, const jlong token, const int state) {
    if (slot < 0 || slot >= 2) {
      return;
    }
    auto *card = cards_[slot];
    if (!card) {
      return;
    }
    card->hosted_ = static_cast<HostedState>(state);
    if (card->hosted_token_ != token || card->hosted_ != HostedState::Live) {
      card->actual_rect_ = {};
      card->hosted_ready_ = false;
      card->map_loaded_ = false;
      card->hosted_rect_ = {};
    }
    card->hosted_token_ = token;
    if (card->hosted_ != HostedState::Live) {
      card->clear();
    }
    if (card->on_screen_) {
      card->mark_layout_dirty();
      card->request_repaint();
    }
  }

  /**
   * 更新虚拟屏实际输出尺寸和卡片可见区域像素尺寸。
   * @param slot 导航为 0，选中的应用为 1
   * @param display_width 虚拟屏输出像素宽
   * @param display_height 虚拟屏输出像素高
   * @param visible_width 卡片可见像素宽
   * @param visible_height 卡片可见像素高
   */
  static void viewport(int slot, int display_width, int display_height, int visible_width, int visible_height) {
    if (slot < 0 || slot >= 2) {
      return;
    }
    auto *card = cards_[slot];
    if (!card || card->is_hosted()) {
      return;
    }
    const auto display = std::array { display_width, display_height };
    const auto visible = std::array { visible_width, visible_height };
    if (card->display_size_ == display && card->view_size_ == visible) {
      return;
    }
    card->display_size_ = display;
    card->view_size_ = visible;
    if (card->on_screen_) {
      card->mark_layout_dirty();
      card->request_repaint();
    }
  }

private:
  /**
   * 把当前绘制裁剪到托管窗口实际覆盖的矩形（本地坐标下调用 clip_rect，内部按矩阵映射到设备像素）。
   * 尚未收到平台上报或变换不是轴对齐缩放平移时返回 false，调用方不做擦除，避免擦出托管窗口外的空洞。
   * @param canvas 目标画布
   * @return 是否已成功设置裁剪
   */
  bool clip_to_actual(yuri::graphics::Canvas *canvas) const noexcept {
    if (actual_rect_[2] <= 0 || actual_rect_[3] <= 0) {
      return false;
    }
    const auto &matrix = canvas->total_matrix();
    if (matrix.skew_x != 0.f || matrix.skew_y != 0.f || matrix.scale_x == 0.f || matrix.scale_y == 0.f) {
      return false;
    }
    const auto map_x = [&matrix](const float x) { return (x - matrix.trans_x) / matrix.scale_x; };
    const auto map_y = [&matrix](const float y) { return (y - matrix.trans_y) / matrix.scale_y; };
    const float x0 = map_x(static_cast<float>(actual_rect_[0]));
    const float x1 = map_x(static_cast<float>(actual_rect_[0] + actual_rect_[2]));
    const float y0 = map_y(static_cast<float>(actual_rect_[1]));
    const float y1 = map_y(static_cast<float>(actual_rect_[1] + actual_rect_[3]));
    canvas->clip_rect(yuri::graphics::Rect::make_ltrb(
      std::min(x0, x1), std::min(y0, y1), std::max(x0, x1), std::max(y0, y1)
    ));
    return true;
  }

  /**
   * 把一次触摸交给卡片所在虚拟屏。
   * @param card 目标卡片
   * @param event 原生触摸事件
   * @param ox 内容区域物理原点横坐标
   * @param oy 内容区域物理原点纵坐标
   * @param action 转发给应用的动作与指针索引
   */
  static void forward(DisplayCard *card, const AInputEvent *event, int ox, int oy, int action) {
    const auto [left, top, w, h] = card->area_;
    const auto count = AMotionEvent_getPointerCount(event);
    constexpr std::size_t kStride = 5;
    std::array<float, 16 * kStride> points {};
    if (count > 16) return;
    for (std::size_t i = 0; i < count; ++i) {
      points[i * kStride] = static_cast<float>(AMotionEvent_getPointerId(event, i));
      points[i * kStride + 1] = (AMotionEvent_getX(event, i) - ox - left) / w;
      points[i * kStride + 2] = (AMotionEvent_getY(event, i) - oy - top) / h;
      points[i * kStride + 3] = AMotionEvent_getPressure(event, i);
      points[i * kStride + 4] = AMotionEvent_getSize(event, i);
    }
    with_host([&](JNIEnv *env, jobject activity) {
      const auto id = env->GetMethodID(env->GetObjectClass(activity), "cardTouch", "(JIJJ[F)V");
      if (!id) return false;
      const auto size = static_cast<jsize>(count * kStride);
      const auto data = env->NewFloatArray(size);
      if (!data) return false;
      env->SetFloatArrayRegion(data, 0, size, points.data());
      env->CallVoidMethod(
        activity,
        id,
        captured_token_,
        action,
        static_cast<jlong>(AMotionEvent_getDownTime(event) / 1000000),
        static_cast<jlong>(AMotionEvent_getEventTime(event) / 1000000),
        data
      );
      return true;
    });
  }

  /** 在首指按下时确定目标，后续所有指针和取消事件均归同一会话。 */
  static bool route(const AInputEvent *event, int ox, int oy) {
    if ((AInputEvent_getSource(event) & AINPUT_SOURCE_TOUCHSCREEN) != AINPUT_SOURCE_TOUCHSCREEN)
      return false;
    const int action = AMotionEvent_getAction(event);
    const int masked = action & AMOTION_EVENT_ACTION_MASK;
    const auto count = AMotionEvent_getPointerCount(event);
    if (swipe.active) {
      if (masked == AMOTION_EVENT_ACTION_MOVE && !swipe.fired && count > 0) {
        const float dx = (average_x(event, count) - swipe.start_x) / swipe.scale;
        const float dy = (average_y(event, count) - swipe.start_y) / swipe.scale;
        if (std::abs(dx) >= kSwipeThreshold && std::abs(dx) > std::abs(dy) * 1.2f) {
          swipe.fired = true;
          if (swipe_callback) swipe_callback(dx < 0 ? -1 : 1);
        }
      }
      if (masked == AMOTION_EVENT_ACTION_UP || masked == AMOTION_EVENT_ACTION_CANCEL) {
        swipe.active = false;
        swipe.fired = false;
      }
      return true;
    }
    if (masked == AMOTION_EVENT_ACTION_DOWN && count) {
      capture_ = -1;
      for (auto *card : cards_) {
        if (!card || !card->is_live()) continue;
        const auto [left, top, w, h] = card->area_;
        const float x = AMotionEvent_getX(event, 0) - ox - left;
        const float y = AMotionEvent_getY(event, 0) - oy - top;
        const float scale = render_scale(*card);
        const float radius = kCardRadius * scale;
        const float dx = std::max(0.f, radius - std::min(x, w - x));
        const float dy = std::max(0.f, radius - std::min(y, h - y));
        if (x < 0 || y < 0 || x >= w || y >= h || dx * dx + dy * dy > radius * radius) continue;
        if (card->overlay_hit_(x / scale, y / scale)) continue;
        capture_ = card->slot_;
        captured_token_ = card->token();
        break;
      }
    }
    if (masked == AMOTION_EVENT_ACTION_POINTER_DOWN && count >= 3 && capture_ >= 0) {
      auto *card = cards_[capture_];
      if (card && captured_token_ == card->token() && card->area_[2])
        forward(card, event, ox, oy, AMOTION_EVENT_ACTION_CANCEL);
      swipe.start_x = average_x(event, count);
      swipe.start_y = average_y(event, count);
      swipe.scale = card ? render_scale(*card) : 1.f;
      swipe.fired = false;
      swipe.active = true;
      capture_ = -1;
      return true;
    }
    if (capture_ < 0) {
      if (pinch_callback && count == 2 &&
          (masked == AMOTION_EVENT_ACTION_POINTER_DOWN || masked == AMOTION_EVENT_ACTION_MOVE)) {
        pinch_callback(std::hypot(AMotionEvent_getX(event, 1) - AMotionEvent_getX(event, 0),
                                  AMotionEvent_getY(event, 1) - AMotionEvent_getY(event, 0)));
      }
      // 保留框架对主指的释放、取消和捕获清理。
      return false;
    }
    auto *card = cards_[capture_];
    if (masked == AMOTION_EVENT_ACTION_CANCEL || masked == AMOTION_EVENT_ACTION_UP) capture_ = -1;
    if (!card || !card->is_live() || captured_token_ != card->token() || !card->area_[2])
      return true;
    if (card->slot_ == 0 && card->is_hosted() && masked == AMOTION_EVENT_ACTION_MOVE) {
      // 只记录实际移动。按住不动或窗口丢失取消事件时，自动恢复常规刷新。
      card->last_move_ = std::chrono::steady_clock::now();
    }
    forward(card, event, ox, oy, action);
    return true;
  }

  /** 与 Native.cardHosted 的状态值一致，Texture 仅表示本地使用虚拟屏。 */
  enum class HostedState : int { Texture = -1, Unavailable = 0, Live = 1, Starting = 2 };

  /** @return 当前卡片是否由同进程的窗口承载 */
  [[nodiscard]] inline bool is_hosted() const noexcept {
    return hosted_ != HostedState::Texture;
  }

  /** 托管卡片没有纹理流，以会话编号和出画状态代替。 */
  [[nodiscard]] inline bool is_live() const noexcept {
    return is_hosted() ? hosted_ == HostedState::Live : stream_ && stream_->live;
  }

  /** 当前会话编号：托管卡片用平台给的令牌，其余用输出面的令牌。 */
  [[nodiscard]] inline jlong token() const noexcept {
    return is_hosted() ? hosted_token_ : (stream_ ? stream_->token : 0);
  }

  int slot_;
  std::function<bool(float, float)> overlay_hit_;
  bool on_screen_ = false;
  HostedState hosted_ = HostedState::Texture; // 托管窗口由系统合成在桌面之下，不消费纹理
  bool hosted_ready_ = false;   // 当前实际矩形的底图也已出画
  bool map_loaded_ = false;     // 本次会话曾完成出画，后续拖动仅保留静态图标
  bool embedded_ = false;       // 桌面要求卡片接管画面（平台上报的嵌入状态）
  jlong hosted_token_ = 0;      // 托管会话编号
  jlong requested_layout_ = 0;  // 等待吸附到位的布局编号
  jlong submitted_layout_ = 0;  // 已发给托管窗口的布局编号
  std::array<int, 4> area_ {};
  std::array<int, 3> output_ {}; // 虚拟屏宽高和输入开关，独立于动画每帧的几何变化
  std::array<int, 2> display_size_ {}; // 虚拟屏实际输出像素尺寸
  std::array<int, 2> view_size_ {};    // 卡片实际可见区域像素尺寸
  std::array<int, 5> hosted_rect_ {};  // 已同步给平台的托管窗口矩形与输入开关
  std::array<int, 2> hosted_size_ {};  // 最近一次提交给托管窗口的尺寸
  std::array<int, 4> actual_rect_ {};  // 平台上报的托管窗口实际生效矩形（内容区像素）
  std::shared_ptr<CardStream> stream_;
  ImagePtr image_;
  bool frozen_ = false;                                // 拖动及吸附期间暂停采样和下层窗口布局
  std::chrono::steady_clock::time_point last_move_ {}; // 最近一次主动移动地图的时刻
  static inline DisplayCard *cards_[2] {};
  static inline int capture_ = -1;
  static inline jlong captured_token_ = 0;
};

bool DisplayCard::map_in_motion() noexcept {
  const auto *const map = cards_[0]; // 地图槽位与原生输入在同一线程访问
  return map && map->is_live() && map->is_hosted()
         && std::chrono::steady_clock::now() - map->last_move_ < std::chrono::milliseconds(350);
}

#endif

} // namespace deepal
