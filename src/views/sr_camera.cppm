// 跟车、环绕、捏合与复位共用同一相机。视图规格与用户操作分别保存。
export module deepal.views.sr_camera;

import std;
import yuri.graphics;
import deepal.services.sr_frame;

export namespace deepal::sr {

struct Lens {
  float fov = 38, distance = 18.2f, pitch = 24.5f, anchor = .685f;
};

// 上下限采用视口内的归一化纵坐标，避开仪表和常驻栏。
struct Framing {
  float top = .015f, bottom = .985f, controls = .985f, free_half_width = 0;
};

class Orbit {
public:
  static constexpr Time reset_delay = 5000000; // 最后一次操作后五秒，按单调钟计时
  float yaw = 0, pitch = 0, zoom = 0;
  bool dragging = false, manual = false;

  void begin() {
    manual = true;
    dragging = true;
    idle_since_ = now_us();
    vx_ = vy_ = 0;
    last_ = now_us();
    target_yaw_ = yaw;
    target_pitch_ = pitch;
  }

  void drag(float dx, float dy, float w, float h) {
    if (!dragging || w < 1 || h < 1) {
      return;
    }
    const Time t = now_us();
    const float dt = std::clamp(float(t - last_) * 1e-6f, .008f, .055f);
    last_ = t;
    // 相机沿水平方向反向环绕，让靠近镜头的车身跟着手指移动。
    const float du = -dx * 2.f * pi / std::max(w, h * .96f), dv = dy * 104.f / h;
    vx_ = std::clamp(std::lerp(vx_, du / dt, .35f), -3.f, 3.f);
    vy_ = std::clamp(std::lerp(vy_, dv / dt, .35f), -60.f, 60.f);
    target_yaw_ += du;
    target_pitch_ += dv;
    idle_since_ = now_us();
  }

  void release(bool cancel = false) {
    dragging = false;
    idle_since_ = now_us();
    if (cancel || now_us() - last_ > 85000) {
      vx_ = vy_ = 0;
    }
  }

  void magnify(float ratio) {
    if (!std::isfinite(ratio) || ratio <= 0) {
      return;
    }
    manual = true;
    idle_since_ = now_us();
    // 先消掉超出当前视口允许范围的请求，反向滚轮一格就能立即退出极限缩放。
    zoom = std::clamp(zoom, min_zoom_, max_zoom_);
    const float start = std::clamp(target_zoom_, min_zoom_, max_zoom_);
    target_zoom_ = std::clamp(start - std::log(ratio), min_zoom_, max_zoom_);
  }

  void reset() {
    manual = false;
    release(true);
    target_yaw_ = target_pitch_ = target_zoom_ = 0;
    yaw = std::remainder(yaw, 2 * pi);
    idle_since_ = now_us();
  }

  void pose(const Lens &lens, float heading, float angle, float distance) {
    begin();
    release(true);
    target_yaw_ = yaw = radians(heading);
    target_pitch_ = pitch = angle - lens.pitch;
    target_zoom_ = zoom = std::log(std::clamp(distance, 4.6f, 70.f) / lens.distance);
  }

  yuri::graphics::scene::Camera step(
    const SceneFrame &data,
    const Lens &lens,
    float aspect,
    float dt,
    const Framing &area = {},
    bool reduced_motion = false,
    Time now = now_us()
  ) {
    dt = std::clamp(dt, 0.f, .1f);
    if (!dragging) {
      if (manual && now - idle_since_ >= reset_delay) {
        reset();
      }
      const float decay = std::exp(-11 * dt);
      target_yaw_ += vx_ * (1 - decay) / 11;
      target_pitch_ += vy_ * (1 - decay) / 11;
      vx_ *= decay;
      vy_ *= decay;
    }
    constexpr float kMinPitch = 5.5f;  // 最低观察俯角
    constexpr float kMaxPitch = 88.3f; // 俯视上限，避免视线与相机上方向平行
    target_pitch_ = std::clamp(target_pitch_, kMinPitch - lens.pitch, kMaxPitch - lens.pitch);
    const auto smooth = [dt, reduced_motion](float a, float b, float speed) {
      return reduced_motion || std::abs(b - a) < .00008f ?
               b :
               std::lerp(a, b, 1 - std::exp(-speed * dt));
    };
    const auto &e = data.ego;
    const float speed =
      e.speed_mps && std::isfinite(*e.speed_mps) ? std::clamp(*e.speed_mps / 36.f, 0.f, 1.f) : 0;
    const float turn =
      e.steering && std::isfinite(*e.steering) ? std::clamp(*e.steering, -.42f, .42f) : 0;
    speed_ = smooth(speed_, manual ? 0 : speed, 2.7f);
    follow_ = smooth(follow_, manual ? 0 : turn * .63f, 4.1f);
    yaw = smooth(yaw, target_yaw_, manual ? 27.f : 6.8f);
    pitch = smooth(pitch, target_pitch_, manual ? 27.f : 6.8f);
    zoom = smooth(zoom, target_zoom_, manual ? 16.f : 6.8f);
    if (std::abs(yaw) > 2 * pi) {
      const float shift = std::round(yaw / (2 * pi)) * 2 * pi;
      yaw -= shift;
      target_yaw_ -= shift;
    }

    const float az = yaw + follow_;
    const float elevation = std::clamp(lens.pitch + pitch - 3.8f * speed_, kMinPitch, kMaxPitch);
    const float el = radians(elevation);
    const float fov = radians(lens.fov + speed_ * 1.8f);
    const float tan_half = std::tan(fov * .5f);
    const Point target { 0, .68f, 0 };
    const Point right { std::cos(az), 0, -std::sin(az) };
    Point back { std::sin(az) * std::cos(el), std::sin(el), std::cos(az) * std::cos(el) };
    const float grade = std::isfinite(e.pitch) ? e.pitch : 0;
    const float cs = std::cos(grade), sn = std::sin(grade);
    std::array<Point, 8> corners;
    std::size_t index = 0;
    for (float x : { -1.21f, 1.21f }) {
      for (float y : { -.04f, 1.56f }) {
        for (float z : { -2.53f, 2.53f }) {
          corners[index++] = Point { x, y * cs - z * sn, z * cs + y * sn } - target;
        }
      }
    }

    // 对车身包围盒的八个角分别解投影不等式，包含后视镜、坡度及近裁剪面。
    // 若坡面托高镜头，用修正后的实际朝向重新求解，之后再选离轴中心。
    const float base = lens.distance + speed_ * 3.7f;
    const float horizontal = tan_half * std::max(.05f, aspect);
    const float vertical = tan_half * std::max(.05f, area.controls - area.top);
    float bound = 4.65f, d = std::min(70.f, base * std::exp(zoom));
    for (int i = 0; i < 3; ++i) {
      const auto up = cross(back, right);
      for (auto q : corners) {
        const auto along = dot(q, back);
        bound = std::max(
          { bound,
            along + std::abs(dot(q, right)) / (.92f * horizontal),
            along + std::abs(dot(q, up)) / vertical }
        );
      }
      d = std::max(bound, d);
      auto eye = target + back * d;
      const float floor = floor_height(data, eye) + .59f;
      if (eye.y >= floor || i == 2) {
        break;
      }
      eye.y = floor;
      d = length(eye - target);
      back = (eye - target) * (1.f / d);
    }
    min_zoom_ = std::log(bound / base);
    max_zoom_ = std::max(min_zoom_, std::min(1.05f, std::log(70.f / base)));
    const auto up = cross(back, right);
    float left_right = 0, top = 0, bottom = 0;
    for (auto q : corners) {
      const float z = d - dot(q, back);
      left_right = std::max(left_right, std::abs(dot(q, right)) / (2 * horizontal * z));
      const float dy = dot(q, up) / (2 * tan_half * z);
      top = std::max(top, dy);
      bottom = std::max(bottom, -dy);
    }
    const float clear = std::clamp((area.free_half_width - left_right) * 24.f, 0.f, 1.f);
    const float lower = std::lerp(area.controls, area.bottom, clear);
    const float pull = std::clamp((lens.distance - d) / (lens.distance * .51f), 0.f, 1.f);
    // 窄屏驻车起点已达 73°。用剩余俯仰行程逐渐居中，两端斜率为零，反向拖动沿原路返回。
    const float start = std::clamp(lens.pitch, 32.f, 73.f);
    const float progress = std::clamp((elevation - start) / (kMaxPitch - start), 0.f, 1.f);
    const float overhead = progress * progress * (3.f - 2.f * progress);
    const float preferred = std::lerp(lens.anchor, .505f, std::max(pull, .85f * overhead));
    const float center =
      std::clamp(preferred, area.top + top, std::max(area.top + top, lower - bottom));
    Point eye = target + back * d;
    eye.y = std::max(eye.y, floor_height(data, eye) + .59f);
    return { eye, target, { 0, 1, 0 }, fov, .105f, 420, { .5f, center } };
  }

private:
  float follow_ = 0, speed_ = 0, vx_ = 0, vy_ = 0;
  Time idle_since_ = 0; // 最后一次拖动结束或缩放的时刻
  float min_zoom_ = -1.6f, max_zoom_ = 1.05f;
  float target_yaw_ = 0, target_pitch_ = 0, target_zoom_ = 0;
  Time last_ = 0;

  static float floor_height(const SceneFrame &f, Point p) {
    float y = 0;
    auto area = [](Point a, Point b) {
      return a.x * b.z - a.z * b.x;
    };
    auto test = [&](Point a, Point b, Point c) {
      if (!valid(a) || !valid(b) || !valid(c)) {
        return;
      }
      Point u = b - a, v = c - a, t = p - a;
      const float denom = area(u, v);
      if (std::abs(denom) < .00001f) {
        return;
      }
      float i = area(t, v) / denom, j = area(u, t) / denom;
      if (i >= -.001f && j >= -.001f && i + j <= 1.001f) {
        y = std::max(y, a.y + i * u.y + j * v.y);
      }
    };
    for (const auto &strip : f.surfaces) {
      for (std::size_t i = 1; i < strip.sections.size(); i++) {
        auto [a, b] = strip.sections[i - 1];
        auto [d, c] = strip.sections[i];
        test(a, b, c);
        test(a, c, d);
      }
    }
    return y;
  }
};

} // namespace deepal::sr
