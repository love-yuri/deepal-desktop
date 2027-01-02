// SR 场景提交器。所有模型、实例和投影参数在此汇合，平台后端不解释车辆语义。
export module deepal.views.sr_scene;

import std;
import yuri.graphics;
import deepal.services.sr_frame;
import deepal.views.sr_road;

namespace deepal::sr::scene_detail {

namespace sc = yuri::graphics::scene;
using sc::MeshPtr;

struct Indicator {
  MeshPtr front, rear;

  void add(sc::Frame &frame, sc::Instance vehicle, bool on) const {
    // 前灯横条常亮白光，闪亮时只给这一侧染色。后灯只在闪亮时覆盖原有灯纹。
    if (on) {
      frame.add(rear, vehicle);
      vehicle.tint = sc::rgba(0xff820a);
    }
    frame.add(front, vehicle);
  }
};

struct Indicators {
  Indicator left, right;
};

/**
 * 在加载时将各档目标网格统一到原厂尺寸，以地面中心作为旋转支点。
 * @param mesh 已合并车灯等部件的本地网格
 * @param shape 车型对应的固定外廓
 * @throws std::runtime_error 网格为空或包围盒退化
 */
void fit_model(sc::Mesh &mesh, const Shape &shape) {
  if (mesh.vertices.empty()) {
    throw std::runtime_error("SR 目标网格为空");
  }
  auto low = mesh.vertices.front().position;
  auto high = low;
  for (const auto &vertex : mesh.vertices) {
    const auto p = vertex.position;
    low = { std::min(low.x, p.x), std::min(low.y, p.y), std::min(low.z, p.z) };
    high = { std::max(high.x, p.x), std::max(high.y, p.y), std::max(high.z, p.z) };
  }
  const auto size = high - low;
  if (!(size.x > 0 && size.y > 0 && size.z > 0)) {
    throw std::runtime_error("SR 目标网格尺寸无效");
  }
  const Point origin { (low.x + high.x) * .5f, low.y, (low.z + high.z) * .5f };
  const Point scale { shape.width / size.x, shape.height / size.y, shape.length / size.z };
  for (auto &vertex : mesh.vertices) {
    const auto p = vertex.position - origin;
    vertex.position = { p.x * scale.x, p.y * scale.y, p.z * scale.z };
    // 非等比变换需要对法线使用逆转置，避免明暗随车型尺寸改变。
    const auto n = vertex.normal;
    vertex.normal = sc::unit({ n.x / scale.x, n.y / scale.y, n.z / scale.z });
  }
}

MeshPtr model(
  const std::filesystem::path &dir,
  Kind kind,
  unsigned lod,
  bool braking,
  Indicators &indicators
) {
  const auto &shape = shapes[std::size_t(kind)];
  const auto doc = yuri::graphics::gltf::load(dir / std::format("{}_{}.glb", shape.asset, lod));
  auto result = std::make_shared<sc::Mesh>();
  result->single_layer = true;
  for (const auto &part : doc.parts) {
    if (kind == Kind::Ego && (part.material == "FrontLeft" || part.material == "FrontRight")) {
      (part.material == "FrontLeft" ? indicators.left : indicators.right).front = part.mesh;
      continue;
    }
    if (kind == Kind::Ego && (part.material == "RearLeft" || part.material == "RearRight")) {
      (part.material == "RearLeft" ? indicators.left : indicators.right).rear = part.mesh;
      continue;
    }
    // 原厂自车 GLB 的各部件共用一张图集；合并网格后统一使用该贴图。
    if (part.mesh->base_color && !result->base_color) {
      result->base_color = part.mesh->base_color;
      // DX11 和 GLES 以 2 + cutoff 传递贴图标志。透视插值可能把恰好 2 的值舍入到
      // 2 以下，导致自车像素被丢弃。RGB 车身图集完全不透明，可留一个色阶的余量。
      if (kind == Kind::Ego) {
        result->alpha_cutoff = 1.f / 255.f;
      }
    }
    const auto offset = std::uint32_t(result->vertices.size());
    for (auto v : part.mesh->vertices) {
      if (part.material == "Panorama") {
        v.surface.w = sc::shading::glass;
      } else if (part.material == "Tail") {
        v.surface.w = sc::shading::channel_r;
      } else if (part.material == "Brake") {
        v.surface.w = sc::shading::channel_r;
        v.surface.z = 8.f;
      } else if (part.material == "Left" || part.material == "Right") {
        v.surface.w = part.material == "Left" ? sc::shading::channel_g : sc::shading::channel_b;
        v.color = sc::rgba(0x703909);
        v.surface.z = 6.f;
      } else if (part.material == "Stop" && braking) {
        v.color = sc::rgba(0xff4566);
        v.surface.z = .72f;
      }
      // 烘入车裙与朝地部件的环境遮蔽，避免阴影随相机旋转。
      if (v.surface.z == 0 && part.material != "Stop") {
        const float h = std::clamp(v.position.y / .86f, 0.f, 1.f);
        const float ao = std::lerp(kind == Kind::Ego ? .56f : .73f, 1.f, h * (2 - h));
        v.color.x *= ao;
        v.color.y *= ao;
        v.color.z *= ao;
      }
      result->vertices.push_back(v);
    }
    for (auto idx : part.mesh->indices) {
      result->indices.push_back(offset + idx);
    }
  }
  if (kind != Kind::Ego) {
    fit_model(*result, shape);
  }
  return result;
}

MeshPtr shadow() {
  auto mesh = std::make_shared<sc::Mesh>();
  for (const sc::Vec2 uv : { sc::Vec2 { 0, 0 }, { 1, 0 }, { 1, 1 }, { 0, 1 } }) {
    mesh->vertices.push_back(
      { { uv.x - .5f, 0, uv.y - .5f },
        { 0, 1, 0 },
        sc::rgba(0x03091a),
        { 1, 0, 0, sc::shading::soft_decal },
        uv }
    );
  }
  mesh->indices = { 0, 1, 2, 0, 2, 3 };
  mesh->transparent = true;
  return mesh;
}

struct Body {
  Point pos, right, up, back;
  float w, h, l;

  /**
   * 从车型表取得与网格相同的外廓，供阴影、遮挡和视锥判断共用。
   * @param p 地面中心
   * @param yaw 航向角，单位为弧度
   * @param pitch 俯仰角，单位为弧度
   * @param shape 固定车型尺寸
   */
  Body(const Point p, const float yaw, const float pitch, const Shape &shape) :
    pos(p), w(shape.width), h(shape.height), l(shape.length) {
    const float c = std::cos(yaw), s = std::sin(yaw), v = std::sin(pitch), u = std::cos(pitch);
    right = { c, 0, -s };
    up = { s * v, u, c * v };
    back = { s * u, -v, c * u };
  }

  /**
   * 只从目标读取位姿和车型。
   * @param t 已通过 drawable 校验的感知目标
   */
  explicit Body(const Target &t) :
    Body(*t.position, t.yaw.value_or(0), t.pitch, shapes[std::size_t(t.kind)]) {
  }

  /**
   * 与实际绘制共用远雾和包围盒剔除规则，保留视口边缘余量。
   * @param u 当前相机的投影常量
   * @return 可见目标的中心深度，完全不可见时为空
   */
  [[nodiscard]] std::optional<float> visible_depth(const sc::Uniforms &u) const {
    const auto depth = sc::project(u, point(0, h * .5f, 0)).z;
    if (depth > u.haze.y + l || !visible(u)) {
      return std::nullopt;
    }
    return depth;
  }

  Point point(float x, float y, float z) const {
    return pos + right * x + up * y + back * z;
  }

  sc::Instance instance(Point scale, Point shift = {}) const {
    return sc::Instance::basis(pos + shift, right * scale.x, up * scale.y, back * scale.z);
  }

  bool visible(const sc::Uniforms &u) const {
    float xmin = 1e9f, ymin = 1e9f, xmax = -1e9f, ymax = -1e9f, zmax = -1e9f;
    for (float a : { -.62f, .62f }) {
      for (float b : { 0.f, 1.f }) {
        for (float c : { -.55f, .55f }) {
          const auto v = sc::project(u, point(w * a, h * b, l * c));
          xmin = std::min(xmin, v.x);
          xmax = std::max(xmax, v.x);
          ymin = std::min(ymin, v.y);
          ymax = std::max(ymax, v.y);
          zmax = std::max(zmax, v.z);
        }
      }
    }
    return zmax >= u.forward.w && xmax >= -.035f && xmin <= 1.035f && ymax >= -.035f
           && ymin <= 1.035f;
  }

  // 从镜头射向自车的有限线段与目标局部包围盒做 slab 测试，排除自车后面的伪遮挡。
  bool blocks(Point eye, Point stop) const {
    const auto v = stop - eye, a = eye - pos;
    float near_t = 0, far_t = .985f;
    auto clip = [&](Point axis, float low, float high) {
      const float p = sc::dot(axis, a), d = sc::dot(axis, v);
      if (std::abs(d) < 1e-6f) {
        return p >= low && p <= high;
      }
      float x = (low - p) / d, y = (high - p) / d;
      near_t = std::max(near_t, std::min(x, y));
      far_t = std::min(far_t, std::max(x, y));
      return near_t < far_t;
    };
    return clip(right, -w * .5f, w * .5f) && clip(up, 0, h) && clip(back, -l * .5f, l * .5f);
  }

  unsigned coverage(Point eye) const {
    unsigned hit = 0;
    for (float z : { -1.86f, 0.f, 1.86f }) {
      for (float y : { .35f, 1.15f }) {
        for (float x : { -.8f, 0.f, .8f }) {
          hit += unsigned(blocks(eye, { x, y, z }));
        }
      }
    }
    return hit;
  }
};

struct Track {
  Kind kind = Kind::Unknown;
  std::uint32_t generation = 0;
  unsigned lod = 1;
  float alpha = 1, dwell = 0;
  bool ghost = false;
  std::uint64_t seen = 0;
};

} // namespace deepal::sr::scene_detail

export namespace deepal::sr {

struct Visibility {
  unsigned drawn = 0, invalid = 0, culled = 0, occluding = 0;
  std::array<unsigned, 3> lod {};
};

class SceneRenderer {
  using MeshPtr = yuri::graphics::scene::MeshPtr;
  std::filesystem::path directory_;
  std::array<std::array<std::array<MeshPtr, 2>, 3>, std::size(shapes)> models_ {};
  scene_detail::Indicators indicators_;
  MeshPtr shadow_ = scene_detail::shadow();
  std::unordered_map<std::uint32_t, scene_detail::Track> tracks_;
  std::uint64_t step_ = 0;
  SceneFrame previous_;                           // 上次绘制的可见输入，不以包序号作为缓存键
  yuri::graphics::scene::FramePtr cached_;        // 保持快照存活，让后端复用已解析的颜色纹理
  std::size_t road_groups_ = 0;                   // 道路组位于自车和目标实例之前
  float width_ = 0, height_ = 0;                  // 视口尺寸还决定目标的细节等级
  bool guardrails_ = false;                       // 护栏立柱数量取决于相机位置
  bool transitioning_ = false;                    // 遮挡透明度或细节等级尚未稳定
  yuri::graphics::scene::Uniforms projection_ {}; // 缓存快照使用的投影和雾距

  /**
   * 按绘制顺序比较可见目标。视野外的变化不重绘，移入和移出都使快照失效。
   * @param data 最新采样
   * @param counts 命中缓存时需更新的剔除统计，单纯查询时为空
   * @return 所有可见实例与缓存相同
   */
  [[nodiscard]] bool
  same_targets(const SceneFrame &data, Visibility *const counts = nullptr) const {
    std::size_t index = 0;
    unsigned invalid = 0, culled = 0;
    for (const auto &target : data.targets) {
      if (index < previous_.targets.size() && target.same_appearance(previous_.targets[index])) {
        ++index;
      } else if (!drawable(target)) {
        ++invalid;
      } else if (!scene_detail::Body(target).visible_depth(projection_)) {
        ++culled;
      } else {
        return false;
      }
    }
    if (index != previous_.targets.size()) {
      return false;
    }
    if (counts) {
      counts->invalid = invalid;
      counts->culled = culled;
    }
    return true;
  }

  MeshPtr mesh(Kind k, unsigned lod, bool braking) {
    const bool lit = braking && shapes[std::size_t(k)].brake_lights && lod < 2;
    auto &m = models_[std::size_t(k)][lod][lit];
    if (!m) {
      m = scene_detail::model(directory_, k, lod, lit, indicators_);
    }
    return m;
  }

public:
  explicit SceneRenderer(const std::filesystem::path &root) : directory_(root / "models") {
  }

  unsigned samples = 4;
  Visibility visibility;

  void clear_history() {
    tracks_.clear();
    cached_.reset();
  }

  /**
   * 判断最新感知能否沿用上次画面。仪表限速和红灯也会影响视图更新。
   * @param data 已插值并叠加仪表信号的采样
   * @return 是否可跳过自主重绘
   */
  [[nodiscard]] bool unchanged(const SceneFrame &data) const {
    return cached_ && !transitioning_ && previous_.ego == data.ego
           && previous_.signals == data.signals && previous_.limit_kmh == data.limit_kmh
           && previous_.same_road(data) && same_targets(data);
  }

  /**
   * 按当前仪表和感知数据生成一帧三维场景。
   * @param data 车辆与环境状态
   * @param camera 当前机位
   * @param width 视口宽度（像素）
   * @param height 视口高度（像素）
   * @param dt 距上一帧的时间（秒）
   * @return 供图形后端绘制的场景
   * @throws std::runtime_error 模型加载失败
   */
  yuri::graphics::scene::FramePtr make(
    const SceneFrame &data,
    const yuri::graphics::scene::Camera &camera,
    const float width,
    const float height,
    const float dt
  ) {
    namespace sc = yuri::graphics::scene;
    using scene_detail::Body;
    const bool same_road =
      cached_ && previous_.same_road(data) && (!guardrails_ || cached_->camera.eye == camera.eye);
    const bool resized = width_ != width || height_ != height;
    if (
      same_road && !transitioning_ && cached_->samples == samples && cached_->camera == camera
      && !resized && previous_.ego == data.ego && same_targets(data, &visibility)
    ) {
      // 红灯和限速影响取景或仪表，只有取景实际变化后才需要重绘三维纹理。
      previous_.signals = data.signals;
      previous_.limit_kmh = data.limit_kmh;
      return cached_;
    }
    auto frame = std::make_shared<sc::Frame>();
    const bool night = data.night.value_or(false);
    frame->camera = camera;
    frame->samples = samples;
    frame->light.horizon = sc::rgba(night ? 0x252d41 : 0xd8e7fa);
    frame->light.direction = { -.48f, .87f, .24f };
    frame->light.ambient = night ? .50f : .628f;
    const auto dist = sc::length(camera.eye - camera.target);
    frame->light.fog_start = dist + 4.1f;
    frame->light.fog_end = dist + (night ? 52.f : 66.f);
    if (same_road) {
      frame->groups.assign(cached_->groups.begin(), cached_->groups.begin() + road_groups_);
    } else {
      draw_road(*frame, data, night);
      road_groups_ = frame->groups.size();
      guardrails_ = std::ranges::any_of(data.markings, [](const Marking &mark) {
        return mark.kind == Mark::guardrail;
      });
      previous_.night = data.night;
      previous_.markings = data.markings;
      previous_.surfaces = data.surfaces;
      previous_.tunnel = data.tunnel;
    }
    const auto u = sc::uniforms(camera, frame->light, width / std::max(height, 1.f));
    const auto contact = [&](const Body &body, const float opacity) {
      // 四周按车宽留相同的柔边，避免长车的阴影在车头和车尾铺得过远。
      const float margin = std::min(body.w * .08f, .16f);
      auto instance =
        body.instance({ body.w + 2 * margin, 1, body.l + 2 * margin }, body.up * .035f);
      instance.tint.w = .60f * opacity;
      frame->add(shadow_, instance, 9700);
    };
    const auto &e = data.ego;
    const Body ego({}, 0, std::isfinite(e.pitch) ? e.pitch : 0, shapes[std::size_t(Kind::Ego)]);
    contact(ego, 1);
    auto vehicle = ego.instance({ 1, 1, 1 });
    // 仪表逐次上报亮灭，再用本地时钟闪烁会截断或跳过刚拨动时的亮灯。
    const bool left = e.left.value_or(false);
    const bool right = e.right.value_or(false);
    vehicle.channels = {
      e.brake.value_or(false) ? 2.f : 0.f, left ? 1.f : 0.f, right ? 1.f : 0.f, 0.f
    };
    frame->add(mesh(Kind::Ego, 0, false), vehicle);
    indicators_.left.add(*frame, vehicle, left);
    indicators_.right.add(*frame, vehicle, right);
    ++step_;
    visibility = {};
    transitioning_ = false;
    previous_.targets.clear();
    for (const auto &t : data.targets) {
      if (!drawable(t)) {
        ++visibility.invalid;
        continue;
      }
      const Body b(t);
      const auto depth = b.visible_depth(u);
      if (!depth) {
        ++visibility.culled;
        continue;
      }
      previous_.targets.push_back(t);
      scene_detail::Track temporary;
      auto &tr = t.id ? tracks_[*t.id] : temporary;
      const bool fresh = tr.kind != t.kind || tr.generation != t.generation || tr.seen + 1 != step_;
      if (fresh) {
        tr = {};
        tr.kind = t.kind;
        tr.generation = t.generation;
      }
      tr.seen = step_;
      const float pixels = b.h * height * u.up.w * .5f / std::max(.1f, *depth);
      // 切换分屏后立即按新视口选档，避免旧尺寸的滞回区间影响新画面。
      const auto lod = sc::choose_lod(pixels, resized ? 1u : tr.lod, 123, 49);
      tr.dwell += dt;
      if (fresh || resized || (tr.dwell >= .16f && lod != tr.lod)) {
        tr.lod = lod;
        tr.dwell = 0;
      }
      if (b.h > 1.93f) {
        const auto hits = b.coverage(camera.eye);
        tr.ghost = hits >= (tr.ghost ? 1u : 2u);
        if (tr.ghost) {
          ++visibility.occluding;
        }
      }
      const float alpha = tr.ghost ? .245f : 1.f;
      tr.alpha =
        fresh ? alpha : std::lerp(tr.alpha, alpha, 1 - std::exp(-(tr.ghost ? 18.f : 9.f) * dt));
      if (std::abs(tr.alpha - alpha) < .003f) {
        tr.alpha = alpha;
      }
      transitioning_ |= tr.alpha != alpha || tr.lod != lod;
      auto item = b.instance({ 1, 1, 1 });
      item.tint.w = tr.alpha * t.opacity;
      contact(b, item.tint.w);
      frame->add(mesh(t.kind, tr.lod, t.brake.value_or(false)), item, *depth);
      ++visibility.lod[tr.lod];
      ++visibility.drawn;
    }
    std::erase_if(tracks_, [this](const auto &it) {
      return it.second.seen != step_;
    });
    previous_.ego = data.ego;
    projection_ = u;
    previous_.signals = data.signals;
    previous_.limit_kmh = data.limit_kmh;
    width_ = width;
    height_ = height;
    cached_ = frame;
    return cached_;
  }
};

} // namespace deepal::sr
