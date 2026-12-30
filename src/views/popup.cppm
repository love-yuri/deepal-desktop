export module deepal.views.popup;

import std;
import yuri.graphics;
import yuri.ui;
import deepal.controls;
import deepal.services.appearance;

using namespace yuri::ui;
using namespace yuri::graphics;

namespace deepal {

float smooth(float start, float end, float progress) {
  const float t = std::clamp((progress - start) / (end - start), 0.f, 1.f);
  return t * t * (3.f - 2.f * t);
}

/**
 * 在弹层接管输入前记录启动控件中心。
 * @param host 弹层所在的窗口
 * @return 与命中路径一致的桌面设计坐标
 */
Point launch_center(const WindowBase &host) {
#ifdef _WIN32
  // 命中路径已经过 ViewBox 逆变换，窗口指针仍以逻辑像素计。
  const auto pointer =
    host.cursor_position() * (kDesignWidth / std::max(1.f, host.content().width()));
#else
  const auto pointer = host.cursor_position();
#endif
  for (const auto &hit : std::views::reverse(host.mouse_router().hover_path())) {
    if (hit.handler) {
      return {pointer.x - hit.x + hit.widget->width() / 2,
              pointer.y - hit.y + hit.widget->height() / 2};
    }
  }
  return pointer;
}

/** 水滴头部向前移动，尾部滞后、收拢。局部坐标的正 X 轴指向面板中心。 */
void draw_tail(Canvas &canvas, const Point offset, float reach, float radius, const Paint &paint) {
  if (reach <= radius) return;
  const float tip = std::min({18.f, radius * .5f, reach - radius});
  const float neck = (reach + radius) * .5f;
  PathBuilder path;
  path.move_to(0, -radius)
    .cubic_to(-radius, -radius, -neck, -tip, -reach, -tip)
    .cubic_to(-reach - 1.33f * tip, -tip, -reach - 1.33f * tip, tip, -reach, tip)
    .cubic_to(-neck, tip, -radius, radius, 0, radius)
    .close();
  canvas.save();
  canvas.rotate(std::atan2(offset.y, offset.x) * 180.f / std::numbers::pi_v<float>);
  canvas.draw_path(path.detach(), paint);
  canvas.restore();
}

} // namespace deepal

export namespace deepal {

/** 控制面板和分屏菜单共用可逆的水滴展开动画。 */
class DropModal final : public Widget {
public:
  explicit DropModal(Widget *parent) : Widget(parent) {}

  void mount(Property<bool> &open, dsl::Create panel) {
    close_ = open.setter();
    dsl::Layers()(
      backdrop([this] { dismiss(); }, dsl::Border().background(mask_)),
      std::move(panel)
    ).mount(this);
    // Popup 首次打开才创建子树，挂到窗口后再读取触发位置；之后复用同一个面板。
    connect(triggers().attached, [this, &open] {
      bind(open, [this](bool shown) {
        if (!shown) {
          animation_manager->cancel(this);
          return;
        }
        origin_ = launch_center(window());
        closing_ = false;
        advance(0.f);
        animate_to(1.f);
      });
    });
  }

  void dismiss() {
    if (closing_) return;
    closing_ = true;
    children_.back()->set_hit_test_mode(HitTestMode::Ignore);
    animate_to(0.f);
  }

  void render(Canvas *canvas) override {
    if (progress_ >= 1.f) return Widget::render(canvas);
    if (progress_ <= 0.f) return;

    canvas->save();
    canvas->translate(x_, y_);
    children_.front()->render(canvas);
    auto &panel = *children_.back();
    const auto bounds = panel.hit_test_bounds();
    const Point target {bounds.center_x(), bounds.center_y()};
    const Point offset = (target - origin_) * smooth(.05f, .92f, progress_);
    const auto center = origin_ + offset;
    canvas->translate(center.x, center.y);

    // 先从控件聚成圆滴，再铺展到实际布局尺寸，保持文字和图标的纵横比。
    const float drop = 24.f * smooth(0.f, .12f, progress_) + 56.f * smooth(.08f, .46f, progress_);
    const float spread = smooth(.3f, 1.f, progress_);
    const float w = std::lerp(2 * drop, bounds.width(), spread);
    const float h = std::lerp(2 * drop, bounds.height(), spread);
    const auto body = Rect::make_xywh(-w / 2, -h / 2, w, h);
    const float radius = std::lerp(std::min(w, h) / 2, style::kSheetRadius, smooth(.4f, 1.f, progress_));
    Paint paint;
    paint.set_color(appearance().dark.get() ? style::kSurfaceDark : style::kSurface);
    const float reach = std::hypot(offset.x, offset.y) * (1.f - smooth(.18f, .58f, progress_));
    draw_tail(*canvas, offset, reach, drop, paint);
    canvas->draw_round_rect(body, radius, radius, paint);

    const float content = smooth(.52f, .86f, progress_);
    if (content > 0.f) {
      canvas->clip_rrect(RRect::make_rect_xy(body, radius, radius));
      canvas->save_layer_alpha(content);
      // 内容与面板同步长大，剩下的圆滴半径给四周留白，避免裁掉标题和关闭按钮。
      canvas->scale(spread, spread);
      canvas->translate(-target.x, -target.y);
      panel.render(canvas);
      canvas->restore();
    }
    canvas->restore();
  }

private:
  void animate_to(float target) {
    const float duration = 210.f * std::abs(target - progress_);
    if (appearance().reduce_motion.get() || duration <= 0.f) return advance(target);
    // 同一 setter 的新动画会替换旧动画，展开中取消也从当前帧原路折返。
    start_animation<&DropModal::advance>(progress_, target, duration);
  }

  void advance(float progress) {
    progress_ = progress;
    const float dim = smooth(0.f, .85f, progress);
    mask_ = with_alpha(kMask, static_cast<Channel>(std::lround(color_alpha(kMask) * dim)));
    children_.back()->set_hit_test_mode(progress >= 1.f ? HitTestMode::Normal : HitTestMode::Ignore);
    if (closing_ && progress <= 0.f) close_(false);
  }

  static constexpr Color kMask = 0x420b1829;
  Property<Color> mask_ {0};
  std::function<void(bool)> close_;
  Point origin_;
  float progress_ = 0.f;
  bool closing_ = false;
};

} // namespace deepal
