export module deepal.views.sr_view;

import std;
import yuri.core;
import yuri.ui;
import yuri.graphics;
#ifdef __ANDROID__
import yuri.platform.android;
#endif
import deepal.controls;
import deepal.app.scheduler;
import deepal.services.appearance;
import deepal.services.display_card;
import deepal.services.sr_feed;
import deepal.views.sr_framing;
import deepal.vehicle_control.vehicle_state;
import deepal.vehicle_control.drive_assist;
import deepal.services.sr_frame;
import deepal.views.sr_camera;
import deepal.views.sr_scene;

using namespace yuri::ui;
using yuri::graphics::Rect;
namespace gfx = yuri::graphics;

export namespace deepal {

/** 车辆卡片的三维视口。与地图使用同一个窗口和绘制队列。 */
class SrView final : public MouseWidget {
public:
  /**
   * 初始化场景渲染参数。
   * @param parent 车辆卡片内容层
   */
  explicit SrView(Widget *parent);

  /** 移除场景手势监听。 */
  ~SrView() override;

  /**
   * 按实际可见区域提交三维场景。
   * @param canvas 桌面画布
   */
  void paint(gfx::Canvas *canvas) override;

protected:
  /**
   * 在三点拖柄下方开始环绕。
   * @param button 按键
   * @param x 横坐标
   * @param y 纵坐标
   * @return 是否接管触摸
   */
  bool on_mouse_press(MouseButton button, float x, float y) override;

  /**
   * 以实际宽高换算相机转角。
   * @param x 横坐标
   * @param y 纵坐标
   * @return 是否正在拖动
   */
  bool on_mouse_move(float x, float y) override;

  /**
   * 松开后恢复桌面的指针路由。
   * @param button 按键
   * @param x 横坐标
   * @param y 纵坐标
   * @return 是否已处理
   */
  bool on_mouse_release(MouseButton button, float x, float y) override;

  /**
   * 取消手势时清除惯性。
   * @param button 被取消的按键
   */
  void on_mouse_cancel(MouseButton button) override;

  /**
   * Windows 滚轮缩放。
   * @param dx 水平滚动量
   * @param dy 垂直滚动量
   * @return 是否已处理
   */
  bool on_mouse_wheel(float dx, float dy) override;

private:
  /** 每个仪表位置只保留最近一次排版，颜色和位置仍由本帧决定。 */
  struct Readout {
    std::string value;                   // 上次显示的文本
    std::shared_ptr<gfx::TextBlob> blob; // 字形图集换代由 TextBlob 自动更新
    float size = 0;                      // 实际字号，含系统缩放
    float offset = 0;                    // 墨迹中心相对基线的偏移
  };

  Readout speed_text_, unit_text_, cruise_text_, limit_text_, warning_text_; // 独立的仪表文字缓存

  /**
   * 更新镜头距离。
   * @param ratio 相对上一帧的缩放倍数
   */
  void zoom(float ratio);

  /**
   * 绘制车速、独立上报的限速和智驾设定速度。
   * @param canvas 桌面画布
   * @param sample 当前场景
   * @param bars 画面延伸到常驻栏下方的范围
   */
  void indicators(gfx::Canvas *canvas, const SrSample &sample, const layout::Insets &bars);

  /**
   * 按仪表状态覆盖感知帧的自车信号。
   * @param frame 当前采样
   */
  void apply_vehicle(sr::SceneFrame &frame) const;

#ifdef __ANDROID__
  /**
   * 在显示刷新时检查是否需要提交新的三维画面或仪表。
   * @param time_ns 显示时钟纳秒
   */
  void on_vsync(std::int64_t time_ns);

  SrCadence cadence_;                             // 与窗口共享的采样节奏
  std::optional<SrSample> ready_;                 // 回调刚取到的场景，绘制时直接消费
  sr::Time sampled_at_ = 0;                       // 防止隐藏期间尚未提交的采样在恢复后被复用
  bool armed_ = false;                            // 仅在实际绘制后续订
  bool moving_ = false;                           // 交互和机位过渡逐次刷新
  bool settling_ = false;                         // 车速跟随等相机运动尚未结束
  bool available_ = false;                        // 上次仪表显示的感知可用状态
  std::optional<gfx::scene::Camera> last_camera_; // 比较自动跟随视角
#endif

  SrFraming framing_;                             // 仪表订阅与停车、行驶、等灯的取景状态
  SrFeed feed_;                                   // 车端只读场景
  sr::SceneRenderer renderer_ { "resources/sr" }; // 按需加载并保留模型
  sr::Orbit orbit_;                               // 用户偏移独立于分屏镜头参数
  sr::Time last_tap_ = 0;                         // 双击时回正镜头
  float tap_x_ = 0, tap_y_ = 0;                   // 第二次抬起应在第一次附近
  sr::Time last_ = 0;                             // 上一帧单调微秒
  float x0_ = 0, y0_ = 0;                         // 上一次拖动位置
  float span_ = 0;                                // 双指间距，零表示单指
  bool failed_ = false;                           // 本次运行的模型加载是否失败
  Scheduler::Handle refresh_;                     // 只有实际绘制后才预约下一帧
};

} // namespace deepal

namespace deepal {

SrView::SrView(Widget *parent) : MouseWidget(parent) {
  const auto refresh = [this](const int) {
    request_repaint();
  };
  // 仪表数据变化直接重绘，感知中断或静止时也能及时响应每次亮灭。
  bind(vehicle().speed_kph, refresh);
  bind(vehicle().gear, [this](const Gear) {
    request_repaint();
  });
  bind(vehicle().brake, refresh);
  bind(vehicle().turn_left, refresh);
  bind(vehicle().turn_right, refresh);
  bind(drive_assist().smart_mode, refresh);
  bind(drive_assist().smart_tone, refresh);
  bind(drive_assist().speed_limit_kph, refresh);
  bind(drive_assist().cruise_kph, refresh);
#ifdef __ANDROID__
  renderer_.samples = 2;
  connect<&SrView::on_vsync>(yuri::platform::android::vsync);
#endif
}

SrView::~SrView() {
#ifdef __ANDROID__
  set_scene_pinch({});
#endif
}

void SrView::indicators(
  gfx::Canvas *const canvas,
  const SrSample &sample,
  const layout::Insets &bars
) {
  const bool dark = appearance().dark.get();
  const auto shade = dark ? 0xcc172137u : 0xc9e0edffu;
  const auto ink = dark ? 0xfff4f7ffu : 0xff101c32u;
  const auto secondary = dark ? 0xffd6e4f8u : 0xff334764u;
  gfx::Paint paint;
  paint.set_color(shade);
  canvas->draw_rect(Rect::make_xywh(0, -bars.top, width(), bars.top + 248), paint);
  canvas->draw_image_rect(
    components::vertical_gradient(shade, shade & 0x00ffffffu), Rect::make_xywh(0, 248, width(), 158)
  );
  if (bars.bottom > 0) {
    // 下方留出半透明过渡，车道延伸到屏幕边缘，底栏图标仍然可辨。
    const float fade = bars.bottom * .65f;
    canvas->draw_image_rect(
      components::vertical_gradient(shade & 0x00ffffffu, shade),
      Rect::make_xywh(0, height() - fade, width(), fade * 1.5f)
    );
    canvas->draw_rect(
      Rect::make_xywh(0, height() + fade * .5f, width(), bars.bottom - fade * .5f), paint
    );
  }
  constexpr float y = 144;
  const auto cx = width() * .5f;
  const float scale = std::clamp(appearance().text_scale.get(), 1.f, 1.2f);
  const auto text =
    [&](
      Readout &label,
      std::string_view value,
      const float x,
      const float center,
      const float size,
      const gfx::Color color,
      const bool bold = false,
      const bool latin = true
    ) {
      if (!label.blob || label.size != size || label.value != value) {
        const auto font = desktop_font(size, bold, latin);
        label.blob = gfx::TextBlob::make(value, font);
        const auto bounds = gfx::text_bounds(font, value);
        label.offset = (bounds.top + bounds.bottom) * .5f;
        label.value = value;
        label.size = size;
      }
      if (label.blob) {
        paint.set_color(color);
        canvas->draw_text_blob(
          label.blob, x - label.blob->advance() * .5f, center - label.offset, paint
        );
      }
    };
  const auto speed = framing_.speed();
  text(speed_text_, speed >= 0 ? std::to_string(speed) : "--", cx, y, 104, ink, true);
  text(unit_text_, "km/h", cx, y + 78, 30 * scale, secondary);
  const auto &assist = drive_assist();
  const int target = assist.cruise_kph.get();
  const int mode = assist.smart_mode.get();
  // 取消接管后属性可能仍保留上一次设定。只在仪表确认激活时使用本车的设定值。
  if (mode >= 1 && mode <= 3 && assist.smart_tone.get() == 1 && target > 0 && target < 255) {
    gfx::Paint stroke;
    stroke.set_style(gfx::PaintStyle::Stroke);
    stroke.set_stroke_width(4);
    stroke.set_color(dark ? 0xffb3c9e6u : 0xff415774u);
    canvas->draw_circle(cx + 180, y, 46, stroke);
    text(cruise_text_, std::to_string(target), cx + 180, y, target < 100 ? 42 : 36, ink, true);
  }
  // 仪表限速独立于场景刷新。只有仪表没有读数时才回退到已校验的感知值。
  const int cluster = assist.speed_limit_kph.get();
  const auto limit = cluster < 0 && sample.available && !failed_ ?
                       sample.frame.limit_kmh.value_or(0) :
                       static_cast<unsigned>(std::max(0, cluster));
  if (limit > 0 && limit <= 400) {
    // 实心标牌阻止车道线透过数字，夜间降低白底亮度。
    const auto x = cx - 180;
    paint.set_color(dark ? 0xfffa4147u : 0xffd91e2du);
    canvas->draw_circle(x, y, 50, paint);
    paint.set_color(dark ? 0xfff4f7ffu : 0xffffffffu);
    canvas->draw_circle(x, y, 44, paint);
    text(limit_text_, std::to_string(limit), x, y, limit < 100 ? 43 : 35, 0xff101722u, true);
  }
  if (!sample.available || failed_) {
    text(
      warning_text_,
      failed_ ? "场景不可用" : "感知数据不可用",
      cx,
      y + 154,
      26 * scale,
      ink,
      false,
      false
    );
  }
}

void SrView::apply_vehicle(sr::SceneFrame &frame) const {
  const auto &state = vehicle();
  const auto speed = framing_.speed();
  frame.ego.speed_mps = speed >= 0 ? std::optional<float>(speed / 3.6f) : std::nullopt;
  if (state.brake.get() >= 0) {
    frame.ego.brake = state.brake.get() == 1;
  }
  frame.ego.left = state.turn_left.get() == 1;
  frame.ego.right = state.turn_right.get() == 1;
  frame.night = appearance().dark.get();
}

#ifdef __ANDROID__
void SrView::on_vsync(const std::int64_t time_ns) {
  if (
    !std::exchange(armed_, false) || !attached_window() || !visible_in_tree() || width() < 2
    || height() < 2 || failed_
  ) {
    return;
  }
  const bool dragging_map = !moving_ && available_ && vehicle().gear.get() == Gear::Park
                            && vehicle().speed_kph.get() == 0 && DisplayCard::map_in_motion();
  const int rate = moving_ ? 60 : dragging_map ? 10 : available_ ? 30 : 5;
  if (cadence_.due(time_ns, rate)) {
    if (moving_ || settling_) {
      request_repaint();
      return;
    }
    const auto now = sr::now_us();
    auto sample = feed_.sample(now);
    apply_vehicle(sample.frame);
    // 即使长时间没有到包也要检查超时，只有可见内容改变才唤醒整窗绘制。
    if (sample.available != available_ || !renderer_.unchanged(sample.frame)) {
      sampled_at_ = now;
      ready_ = std::move(sample);
      request_repaint();
      return;
    }
  }
  armed_ = yuri::platform::android::request_vsync();
}
#endif

void SrView::paint(gfx::Canvas *const canvas) {
  if (width() < 2 || height() < 2) {
    return;
  }
  const auto now = sr::now_us();
  const float dt = std::clamp(float(now - last_) * 1e-6f, 0.f, .1f);
  last_ = now;
#ifdef __ANDROID__
  // 只在本次显示周期内复用采样。切后台、换位或重建表面后重新判断各路感知是否超时。
  constexpr sr::Time kRefreshUs = 1'000'000 / 60;
  auto sample = ready_ && now - sampled_at_ <= kRefreshUs ? std::move(*ready_) : feed_.sample(now);
  ready_.reset();
#else
  auto sample = feed_.sample(now);
#endif
  auto &frame = sample.frame;
  const auto &state = vehicle();
  const bool red = std::ranges::contains(frame.signals, sr::Signal::red);
  framing_.update(state.gear.get(), state.speed_kph.get(), state.brake.get() == 1, red, now);
  apply_vehicle(frame);
  const bool manual = orbit_.manual;
  const auto lens = framing_.lens(width(), dt, manual, appearance().reduce_motion.get());
  // 镜头避开上方车速区，车身下方不再预留操作栏。
  const auto top = std::min(.45f, 328.f / height());
  constexpr float bottom = .985f;
  auto camera = orbit_.step(
    frame,
    lens,
    width() / height(),
    dt,
    { top, bottom, bottom, 0 },
    appearance().reduce_motion.get(),
    now
  );
  // 按安全区计算相机与手势，只扩展视锥。切换全屏时不拉伸车身，也不让常驻栏截住自车。
  const auto bars = parent_ ? parent_->margin() : layout::Insets {};
  const float scene_height = height() + bars.top + bars.bottom;
  if (scene_height > height()) {
    camera.center.y = (bars.top + camera.center.y * height()) / scene_height;
    camera.fov_y = 2.f * std::atan(std::tan(camera.fov_y * .5f) * scene_height / height());
  }
  if (!failed_) {
    try {
      canvas->draw_scene(
        renderer_.make(frame, camera, width(), scene_height, dt),
        Rect::make_xywh(0, -bars.top, width(), scene_height)
      );
    } catch (const std::exception &) {
      failed_ = true;
    }
  }
  indicators(canvas, sample, bars);
  if (!failed_ && !refresh_.pending()) {
    const bool moving = framing_.pending() || manual || std::abs(orbit_.yaw) > .0001f
                        || std::abs(orbit_.pitch) > .0001f || std::abs(orbit_.zoom) > .0001f;
#ifdef __ANDROID__
    moving_ = moving;
    available_ = sample.available;
    settling_ = !last_camera_ || *last_camera_ != camera;
    last_camera_ = camera;
    armed_ = yuri::platform::android::request_vsync();
    if (armed_) {
      return;
    }
#else
    if (!moving) {
      return;
    }
#endif
    // Windows 预览和缺少原生刷新源的设备使用一次性兜底，隐藏卡片不续订。
    const int interval = moving ? 16 : sample.available ? 33 : 200;
    refresh_ = scheduler().after(std::chrono::milliseconds(interval), [this] {
      refresh_.cancel();
      request_repaint();
    });
  }
}

bool SrView::on_mouse_press(const MouseButton button, const float x, const float y) {
  if (button != MouseButton::Left || y < 104 || failed_) {
    return false;
  }
  x0_ = x;
  y0_ = y;
  grab_mouse();
#ifdef __ANDROID__
  set_scene_pinch([this](const float distance) {
    if (distance < 6) {
      return;
    }
    if (span_ >= 6) {
      zoom(distance / span_);
    } else {
      orbit_.release(true);
    }
    span_ = distance;
  });
#endif
  return true;
}

bool SrView::on_mouse_move(const float x, const float y) {
  if (!has_mouse_grab() || span_ > 0) {
    return false;
  }
  const float dx = x - x0_, dy = y - y0_;
  if (!orbit_.dragging) {
    if (std::hypot(dx, dy) < 6) {
      return true;
    }
    last_tap_ = 0;
    orbit_.begin();
  }
  orbit_.drag(dx, dy, width(), height());
  x0_ = x;
  y0_ = y;
  request_repaint();
  return true;
}

bool SrView::on_mouse_release(const MouseButton button, const float x, const float y) {
  if (!has_mouse_grab() || button != MouseButton::Left) {
    return false;
  }
#ifdef __ANDROID__
  set_scene_pinch({});
#endif
  if (!orbit_.dragging && span_ == 0 && std::hypot(x - x0_, y - y0_) < 6) {
    const auto now = sr::now_us();
    if (last_tap_ && now - last_tap_ <= 350000 && std::hypot(x - tap_x_, y - tap_y_) <= 48) {
      orbit_.reset();
      last_tap_ = 0;
      request_repaint();
    } else {
      last_tap_ = now;
      tap_x_ = x;
      tap_y_ = y;
    }
  }
  span_ = 0;
  orbit_.release(appearance().reduce_motion.get());
  release_mouse();
  return true;
}

void SrView::on_mouse_cancel(const MouseButton button) {
  // 框架在发送取消通知之前已解除捕获，不能靠 has_mouse_grab() 判断是否清理。
  if (button == MouseButton::Left) {
#ifdef __ANDROID__
    set_scene_pinch({});
#endif
    span_ = 0;
    orbit_.release(true);
  }
}

void SrView::zoom(const float ratio) {
  last_tap_ = 0;
  orbit_.magnify(ratio);
  request_repaint();
}

bool SrView::on_mouse_wheel(const float, const float dy) {
  if (dy == 0 || failed_) {
    return false;
  }
  zoom(dy > 0 ? 1.12f : 1.f / 1.12f);
  return true;
}

} // namespace deepal
