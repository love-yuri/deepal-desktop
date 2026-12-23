module;
#ifdef __ANDROID__
#include <android/input.h>
#include <android/surface_texture.h>
#include <android/surface_texture_jni.h>
#endif

export module deepal.services.display_card;

#ifdef __ANDROID__
import std;
import yuri.core;
import yuri.ui;
import yuri.graphics;
import yuri.platform.android;
import deepal.app.platform;
import deepal.controls;

namespace deepal {

using yuri::graphics::Image;
using yuri::graphics::ImagePtr;
using yuri::ui::Widget;
using FrameResult = Image::External::Frame;

std::function<void(int)> swipe_callback; // 三指横向滑动回调：-1 向左，+1 向右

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

  /** 清理上一应用画面，避免快速切换时显示旧内容。 */
  void clear() {
    stream_.reset();
    image_.reset();
    area_ = {};
    output_ = {};
    display_size_ = {};
    view_size_ = {};
    request_repaint();
  }

  /**
   * @param canvas 目标画布，继承父级的缩放、裁剪和不透明度
   */
  void render(yuri::graphics::Canvas *canvas) override {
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
   */
  void place(int left, int top, int width, int height, bool enabled, int opening) {
    on_screen_ = width > 0 && height > 0;
    const bool interactive = enabled && on_screen_;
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
    if (!card) return;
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
    } else if (event == 1) {
      if (stream->pending) return;
      stream->pending = true;
    } else {
      stream->probe = true;
    }
    if (card->on_screen_) card->request_repaint();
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
    if (!card) {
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
      card->request_repaint();
    }
  }

private:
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
        if (!card || !card->stream_ || !card->stream_->live) continue;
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
        captured_token_ = card->stream_->token;
        break;
      }
    }
    if (masked == AMOTION_EVENT_ACTION_POINTER_DOWN && count >= 3 && capture_ >= 0) {
      auto *card = cards_[capture_];
      if (card && card->stream_ && captured_token_ == card->stream_->token && card->area_[2])
        forward(card, event, ox, oy, AMOTION_EVENT_ACTION_CANCEL);
      swipe.start_x = average_x(event, count);
      swipe.start_y = average_y(event, count);
      swipe.scale = card ? render_scale(*card) : 1.f;
      swipe.fired = false;
      swipe.active = true;
      capture_ = -1;
      return true;
    }
    if (capture_ < 0) return false;
    auto *card = cards_[capture_];
    if (masked == AMOTION_EVENT_ACTION_CANCEL || masked == AMOTION_EVENT_ACTION_UP) capture_ = -1;
    if (!card || !card->stream_ || captured_token_ != card->stream_->token || !card->area_[2])
      return true;
    forward(card, event, ox, oy, action);
    return true;
  }

  int slot_;
  std::function<bool(float, float)> overlay_hit_;
  bool on_screen_ = false;
  std::array<int, 4> area_ {};
  std::array<int, 3> output_ {}; // 虚拟屏宽高和输入开关，独立于动画每帧的几何变化
  std::array<int, 2> display_size_ {}; // 虚拟屏实际输出像素尺寸
  std::array<int, 2> view_size_ {};    // 卡片实际可见区域像素尺寸
  std::shared_ptr<CardStream> stream_;
  ImagePtr image_;
  static inline DisplayCard *cards_[2] {};
  static inline int capture_ = -1;
  static inline jlong captured_token_ = 0;
};

} // namespace deepal
#endif
