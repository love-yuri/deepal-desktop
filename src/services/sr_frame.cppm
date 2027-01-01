// 与传输无关的 SR 帧。以自车车身地面中心为原点，米，+X 右、+Y 上、-Z 前。
export module deepal.services.sr_frame;

import std;
import yuri.graphics;

export namespace deepal::sr {

using Point = yuri::graphics::scene::Vec3;
using Time = std::int64_t; // 单调时钟微秒

inline Time now_us() {
  return std::chrono::duration_cast<std::chrono::microseconds>(
           std::chrono::steady_clock::now().time_since_epoch()
  )
    .count();
}

constexpr float pi = std::numbers::pi_v<float>;

constexpr float radians(float deg) {
  return deg * pi / 180.f;
}

inline float delta_angle(float to, float from) {
  return std::remainder(to - from, 2 * pi);
}

enum class Kind : std::uint8_t {
  Ego,
  Sedan,
  Suv,
  Van,
  BoxTruck,
  Semi,
  Rider,
  Person,
  Cone,
  Truck,
  TwoWheeler,
  Bus,
  LargeBus,
  LargeTruck,
  Unknown
};

struct Shape {
  std::string_view asset;      // 模型文件名前缀
  float width, height, length; // 网格的基准尺寸，单位为米
  bool brake_lights = false;   // 近景和中景包含可点亮的制动灯材质
};

// 只表示自制网格的建模尺寸。数据有实测长宽时按实测值缩放。
constexpr Shape shapes[] {
  { "ego", 1.946f, 1.49f, 4.88f },
  { "sedan", 1.844f, 1.49f, 4.62f, true },
  { "suv", 1.916f, 1.70f, 4.72f, true },
  { "van", 1.93f, 2.01f, 5.12f, true },
  { "box_truck", 2.22f, 3.19f, 7.38f },
  { "semi", 2.43f, 3.92f, 15.10f },
  { "rider", .67f, 1.67f, 1.78f },
  { "person", .54f, 1.76f, .70f },
  { "cone", .41f, .75f, .41f },
  { "truck", 2.22f, 2.80f, 7.38f },
  { "two_wheeler", .67f, 1.08f, 1.78f },
  { "bus", 2.4f, 3.16f, 9.f, true },
  { "large_bus", 2.5f, 3.42f, 12.f, true },
  { "large_truck", 2.48f, 3.84f, 11.62f, true }
};
static_assert(std::size(shapes) == std::size_t(Kind::Unknown));

struct Target {
  std::optional<std::uint32_t> id;
  Kind kind = Kind::Unknown;
  std::optional<Point> position; // 地面中心
  std::optional<float> yaw;      // 相对车头，左转为正，弧度
  std::optional<float> width, height, length;
  std::optional<bool> brake;
  float pitch = 0; // 正值车头抬高
  std::optional<std::uint32_t> source_type;
  std::uint32_t generation = 0;
  float opacity = 1; // 仅呈现层
};

enum class Mark : std::uint8_t {
  solid,
  dashed,
  double_solid,
  curb,
  arrow,
  stop,
  zebra,
  path,
  double_dashed,
  dashed_solid,
  solid_dashed,
  guardrail,
  wall
};

enum class Ink : std::uint8_t { white, yellow, blue, red, grey, green, white_yellow };

struct Marking {
  Mark kind = Mark::solid;
  Ink ink = Ink::white;
  float width = .105f;
  // zebra 的四角依次为左下、右下、右上、左上。旧的两点横道仍按中心线和宽度绘制。
  std::vector<Point> points;
  float phase = 0, dash = 3, gap = 5;
  std::uint64_t line_id = 0; // 仅用于道路帧间匹配。
};

// 一对一排列的左右路面边界。没有有效区域时只保留环境地面。
struct Pavement {
  std::vector<std::array<Point, 2>> sections;
};

enum class Signal : std::uint8_t { off, red, amber, green, flashing_amber, flashing_green };

struct Ego {
  std::optional<float> speed_mps, steering; // 方向盘信号经适配器换算后的前轮弧度
  std::optional<bool> brake, left, right;
  float pitch = 0;
};

struct SceneFrame {
  std::uint64_t sequence = 0;
  Time received_us = 0;
  std::optional<Time> measured_us;
  Ego ego;
  std::vector<Target> targets;
  std::vector<Marking> markings;
  std::vector<Pavement> surfaces;
  std::vector<std::array<Point, 2>> tunnel; // 每对点为隧道截面左右脚点
  std::optional<unsigned> limit_kmh;
  std::vector<Signal> signals;
  std::optional<bool> night;
};

inline bool valid(Point p) {
  // 限制病态输入造成的曲线细分开销，非传感器量程。
  return std::abs(p.x) <= 5000 && std::abs(p.y) <= 500 && std::abs(p.z) <= 5000;
}

inline bool drawable(const Target &v) {
  const auto size_ok = [](std::optional<float> x) {
    return !x || (*x >= .04f && *x <= 60.f);
  };
  return v.id && *v.id && v.kind > Kind::Ego && v.kind < Kind::Unknown && v.position
         && valid(*v.position)
         && ((v.yaw && std::isfinite(*v.yaw)) || (v.kind == Kind::Cone && !v.yaw))
         && size_ok(v.width) && size_ok(v.height) && size_ok(v.length) && std::isfinite(v.pitch)
         && std::abs(v.pitch) < 1.57f && v.opacity > 0 && v.opacity <= 1;
}

} // namespace deepal::sr
