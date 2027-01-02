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
  MiniCar,
  Scooter,
  Unknown
};

struct Shape {
  std::string_view asset;      // 模型文件名前缀
  float width, height, length; // 固定显示尺寸，单位为米
  bool brake_lights = false;   // 近景和中景包含可点亮的制动灯材质
};

// C518 SceneRebuild 预制体的网格包围盒，含车灯和后视镜，取到毫米。
// 自车保留居中车模，BoxTruck 和 Semi 仅用于 Windows 预览。
constexpr Shape shapes[] {
  { "ego", 1.946f, 1.49f, 4.88f },
  { "sedan", 2.208f, 1.552f, 4.798f, true },
  { "suv", 2.103f, 1.592f, 4.628f, true },
  { "van", 2.212f, 1.875f, 4.664f, true },
  { "box_truck", 2.22f, 3.19f, 7.38f },
  { "semi", 2.43f, 3.92f, 15.10f },
  { "rider", .779f, 1.799f, 2.055f },
  { "person", .484f, 1.734f, .831f },
  { "cone", .600f, .809f, .600f },
  { "truck", 2.374f, 2.824f, 7.993f },
  { "two_wheeler", .779f, 1.167f, 2.055f },
  { "bus", 3.046f, 3.061f, 10.399f, true },
  { "large_bus", 2.934f, 2.956f, 15.242f, true },
  { "large_truck", 2.607f, 3.270f, 12.957f, true },
  { "sedan", 1.692f, 1.368f, 2.982f, true },
  { "two_wheeler", .475f, 1.059f, .951f }
};
static_assert(std::size(shapes) == std::size_t(Kind::Unknown));

struct Target {
  std::optional<std::uint32_t> id;
  Kind kind = Kind::Unknown;
  std::optional<Point> position;              // 地面中心
  std::optional<float> yaw;                   // 相对车头，左转为正，弧度
  std::optional<float> width, height, length; // 感知尺寸仅供诊断，不参与绘制
  std::optional<bool> brake;
  float pitch = 0; // 正值车头抬高
  std::optional<std::uint32_t> source_type;
  std::uint32_t generation = 0;
  float opacity = 1; // 仅呈现层

  /** 包括目标代次、姿态和淡入淡出进度。 */
  constexpr bool operator==(const Target &) const = default;

  /**
   * 比较影响场景的属性，忽略感知尺寸抖动和同一模型的报文分类别名。
   * @param other 上一次提交的目标
   * @return 是否可复用上次绘制结果
   */
  [[nodiscard]] constexpr bool same_appearance(const Target &other) const {
    return id == other.id && generation == other.generation && kind == other.kind
           && position == other.position && yaw == other.yaw && pitch == other.pitch
           && brake == other.brake && opacity == other.opacity;
  }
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

  /** 比较线型、颜色和所有插值后的采样点。 */
  bool operator==(const Marking &) const = default;
};

// 一对一排列的左右路面边界。没有有效区域时只保留环境地面。
struct Pavement {
  std::vector<std::array<Point, 2>> sections;

  /** 比较两侧边界。 */
  bool operator==(const Pavement &) const = default;
};

enum class Signal : std::uint8_t { off, red, amber, green, flashing_amber, flashing_green };

struct Ego {
  std::optional<float> speed_mps, steering; // 方向盘信号经适配器换算后的前轮弧度
  std::optional<bool> brake, left, right;
  float pitch = 0;

  /** 比较自车姿态和灯光状态。 */
  constexpr bool operator==(const Ego &) const = default;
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

  /**
   * 比较道路几何与材质，忽略仅表示到达顺序的时间戳。
   * @param other 另一次采样
   * @return 是否可以复用相同视角下的道路
   */
  [[nodiscard]] bool same_road(const SceneFrame &other) const {
    return night == other.night && markings == other.markings && surfaces == other.surfaces
           && tunnel == other.tunnel;
  }
};

inline bool valid(Point p) {
  // 限制病态输入造成的曲线细分开销，非传感器量程。
  return std::abs(p.x) <= 5000 && std::abs(p.y) <= 500 && std::abs(p.z) <= 5000;
}

inline bool drawable(const Target &v) {
  return v.id && *v.id && v.kind > Kind::Ego && v.kind < Kind::Unknown && v.position
         && valid(*v.position)
         && ((v.yaw && std::isfinite(*v.yaw)) || (v.kind == Kind::Cone && !v.yaw))
         && std::isfinite(v.pitch) && std::abs(v.pitch) < 1.57f && v.opacity > 0 && v.opacity <= 1;
}

} // namespace deepal::sr
