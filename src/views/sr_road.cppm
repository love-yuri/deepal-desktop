// 道路几何只来自本帧给出的边界与标线。虚线相位在连续折线上按弧长累计。
export module deepal.views.sr_road;

import std;
import yuri.graphics;
import deepal.services.sr_frame;

namespace deepal::sr::road {

namespace sc = yuri::graphics::scene;

sc::Vec4 color(Ink ink) {
  switch (ink) {
    case Ink::yellow: return sc::rgba(0xf3ce75);
    case Ink::blue: return sc::rgba(0x62beff);
    case Ink::red: return sc::rgba(0xec6464);
    case Ink::green: return sc::rgba(0x46e8be);
    case Ink::grey: return sc::rgba(0x6a788e);
    default: return sc::rgba(0xe6edf9);
  }
}

class Builder {
  std::shared_ptr<sc::Mesh> solid_ = std::make_shared<sc::Mesh>();
  std::shared_ptr<sc::Mesh> path_ = std::make_shared<sc::Mesh>();
  static constexpr std::size_t budget = 240000;
  std::size_t rail_parts_ = 0; // 护栏单独限额，不占用车道线的顶点预算

  /**
   * 构造横杆和立柱共用的单位方材，顶面和侧面分别着色。
   * @return 以几何中心为原点的网格
   */
  static sc::MeshPtr rail_mesh();

  /**
   * 沿一段连续的实测折线放置横杆、主立柱和细栏杆。
   * @param dest 接收实例的场景
   * @param points 已分段去重的护栏脚点
   * @param width 主立柱宽度，单位为米
   * @param dark 是否使用夜间配色
   */
  void guardrail(sc::Frame &dest, std::span<const Point> points, float width, bool dark);

  static void quad(
    sc::Mesh &m,
    Point a,
    Point b,
    Point c,
    Point d,
    sc::Vec4 rgb,
    float mode = sc::shading::unlit,
    float side_fade = 1
  ) {
    if (m.vertices.size() >= budget) {
      return;
    }
    const auto k = std::uint32_t(m.vertices.size());
    const auto n = sc::unit(sc::cross(b - a, c - a));
    for (auto v : { a, b, c, d }) {
      auto col = rgb;
      if (m.vertices.size() == k || m.vertices.size() == k + 3) {
        col.w *= side_fade;
      }
      m.vertices.push_back({ v, n, col, { .91f, 0, 0, mode } });
    }
    m.indices.insert(m.indices.end(), { k, k + 1, k + 2, k, k + 2, k + 3 });
  }

  static Point lateral(Point segment) {
    return sc::unit({ -segment.z, 0, segment.x }, { 1, 0, 0 });
  }

  void
  ribbon(const Marking &mark, Point a, Point b, Point la, Point lb, float width, float offset) {
    const Point lift { 0, mark.kind == Mark::path ? .026f : .014f, 0 };
    a = a + lift + la * offset;
    b = b + lift + lb * offset;
    const Point xa = la * (width * .5f), xb = lb * (width * .5f);
    const auto ink = mark.ink == Ink::white_yellow && offset > 0 ? Ink::yellow : mark.ink;
    auto col = color(ink);
    if (mark.kind == Mark::curb || mark.kind == Mark::wall) {
      const Point h { 0, mark.kind == Mark::wall ? .9f : .135f, 0 };
      quad(*solid_, a - xa + h, a + xa + h, b + xb + h, b - xb + h, col);
      col.x *= .55f;
      col.y *= .55f;
      col.z *= .55f;
      for (auto s : { -1.f, 1.f }) {
        quad(*solid_, a + xa * s, b + xb * s, b + xb * s + h, a + xa * s + h, col);
      }
      quad(*solid_, a - xa, a + xa, a + xa + h, a - xa + h, col);
      quad(*solid_, b - xb, b + xb, b + xb + h, b - xb + h, col);
    } else if (mark.kind == Mark::path) {
      col.w = .52f;
      for (auto s : { -1.f, 1.f }) {
        quad(*path_, a + xa * s, a, b, b + xb * s, col, sc::shading::unlit, .12f);
        auto edge = col;
        edge.w = .81f;
        quad(*path_, a + xa * s, a + xa * s * 1.045f, b + xb * s * 1.045f, b + xb * s, edge);
      }
    } else {
      quad(*solid_, a - xa, a + xa, b + xb, b - xb, col);
    }
  }

  // DDS 的横道是四边形。条纹沿左右边之间重复，分别插值远近两条边，
  // 使倾斜、梯形和路口侧向的横道都贴合实际角点。
  void crossing(const Marking &mark) {
    const auto &p = mark.points;
    if (!std::ranges::all_of(p, valid) || !(mark.dash >= .04f && mark.gap >= .04f)) {
      return;
    }
    const float width = (sc::length(p[1] - p[0]) + sc::length(p[2] - p[3])) * .5f;
    const float period = mark.dash + mark.gap;
    if (!(width > .1f && width <= 200.f && period <= 1000.f)) {
      return;
    }
    const auto count = std::max(1, int(std::round(width / period)));
    const float inset = .5f * mark.gap / period;
    const Point lift { 0, .016f, 0 };
    const auto edge = [&](unsigned a, unsigned b, float u) {
      return p[a] + (p[b] - p[a]) * u + lift;
    };
    for (int i = 0; i < count && solid_->vertices.size() < budget; ++i) {
      const auto a = (i + inset) / count, b = (i + 1 - inset) / count;
      quad(*solid_, edge(0, 1, a), edge(0, 1, b), edge(3, 2, b), edge(3, 2, a), color(mark.ink));
    }
  }

  void stroke(const Marking &mark, std::span<const Point> p) {
    if (p.size() < 2 || !(mark.width > 0 && mark.width <= 20)) {
      return;
    }
    const bool pair = mark.kind == Mark::double_dashed || mark.kind == Mark::dashed_solid
                      || mark.kind == Mark::solid_dashed;
    const bool patterned = mark.kind == Mark::dashed || mark.kind == Mark::zebra || pair;
    const float period = mark.dash + mark.gap;
    if (
      patterned
      && (!(mark.dash >= .04f && mark.gap >= .04f && period <= 1000.f) || !std::isfinite(mark.phase))
    ) {
      return;
    }
    float phase = patterned ? std::fmod(mark.phase, period) : 0;
    if (phase < 0) {
      phase += period;
    }
    Point la = lateral(p[1] - p[0]);
    for (std::size_t i = 1; i < p.size() && solid_->vertices.size() < budget; ++i) {
      const auto a = p[i - 1], b = p[i], seg = b - a;
      const float len = sc::length(seg);
      const auto n = lateral(seg);
      Point lb = n;
      if (i + 1 < p.size()) {
        const auto tangent = sc::unit(n + lateral(p[i + 1] - b), n);
        lb = tangent * (1 / std::max(.56f, sc::dot(tangent, n)));
      }
      if (mark.kind == Mark::double_solid) {
        for (auto s : { -1.f, 1.f }) {
          ribbon(mark, a, b, la, lb, mark.width, s * mark.width * 1.12f);
        }
      } else if (patterned) {
        const float offset = mark.width * 1.12f;
        if (mark.kind == Mark::dashed_solid) {
          ribbon(mark, a, b, la, lb, mark.width, offset);
        }
        if (mark.kind == Mark::solid_dashed) {
          ribbon(mark, a, b, la, lb, mark.width, -offset);
        }
        float t = 0;
        while (t < len && solid_->vertices.size() < budget) {
          const bool on = phase < mark.dash;
          const float next = (on ? mark.dash : period) - phase;
          const float end = std::min(len, t + next);
          if (!(end > t)) {
            break;
          }
          if (on) {
            const float u = t / len, v = end / len;
            const auto segment = [&](float x) {
              ribbon(
                mark,
                a + seg * u,
                a + seg * v,
                la + (lb - la) * u,
                la + (lb - la) * v,
                mark.width,
                x
              );
            };
            if (!pair) {
              segment(0);
            } else {
              if (mark.kind != Mark::solid_dashed) {
                segment(-offset);
              }
              if (mark.kind != Mark::dashed_solid) {
                segment(offset);
              }
            }
          }
          phase = end >= t + next ? (on ? mark.dash : 0.f) : phase + (end - t);
          if (phase >= period) {
            phase = 0;
          }
          t = end;
        }
      } else if (mark.kind == Mark::arrow && i == p.size() - 1) {
        const auto stem = b - seg * std::min(.85f, mark.width * 3.65f / len);
        ribbon(mark, a, stem, la, n, mark.width, 0);
        const Point off { 0, .014f, 0 };
        const auto x = n * (mark.width * 1.64f);
        quad(*solid_, stem + off - x, stem + off + x, b + off, b + off, color(mark.ink));
      } else {
        ribbon(mark, a, b, la, lb, mark.width, 0);
      }
      la = lb;
    }
  }

public:
  void build(sc::Frame &dest, const SceneFrame &frame, bool dark) {
    float depth = -.034f;
    const auto asphalt = sc::rgba(dark ? 0x171d2d : 0x96b9e6);
    for (const auto &strip : frame.surfaces) {
      for (std::size_t i = 1; i < strip.sections.size(); i++) {
        auto [a, b] = strip.sections[i - 1];
        auto [d, c] = strip.sections[i];
        if (!valid(a) || !valid(b) || !valid(c) || !valid(d)) {
          continue;
        }
        depth = std::min({ depth, a.y - .034f, b.y - .034f, c.y - .034f, d.y - .034f });
        quad(*solid_, a, b, c, d, asphalt, sc::shading::ground);
      }
    }
    // 隧道只按显式截面挤出。沿拱顶分色形成连续灯带。
    auto arch = [](const std::array<Point, 2> &base, float t) {
      const auto span = base[1] - base[0];
      const float angle = (t - .5f) * pi;
      return base[0] + span * (.5f + .5f * std::sin(angle))
             + Point { 0, 4.9f * std::cos(angle), 0 };
    };
    for (std::size_t i = 1; i < frame.tunnel.size(); i++) {
      const auto &a = frame.tunnel[i - 1], &b = frame.tunnel[i];
      if (!valid(a[0]) || !valid(a[1]) || !valid(b[0]) || !valid(b[1])) {
        continue;
      }
      for (int j = 0; j < 36; ++j) {
        const float u = j / 36.f, v = (j + 1) / 36.f;
        const bool lit = j == 8 || j == 27;
        quad(
          *solid_,
          arch(a, u),
          arch(b, u),
          arch(b, v),
          arch(a, v),
          sc::rgba(
            lit        ? 0xacc8ed :
            i % 4 == 0 ? 0x30384b :
                         0x202636
          )
        );
      }
    }
    const auto base = sc::rgba(dark ? 0x1c2234 : 0xaccbf1);
    quad(
      *solid_,
      { -400, depth, 400 },
      { 400, depth, 400 },
      { 400, depth, -400 },
      { -400, depth, -400 },
      base,
      sc::shading::ground
    );
    std::vector<Point> piece;
    for (const auto &mark : frame.markings) {
      if (mark.kind == Mark::zebra && mark.points.size() == 4) {
        crossing(mark);
        continue;
      }
      const auto flush = [&] {
        if (mark.kind == Mark::guardrail) {
          guardrail(dest, piece, mark.width, dark);
        } else {
          stroke(mark, piece);
        }
        piece.clear();
      };
      for (auto pt : mark.points) {
        if (!valid(pt)) {
          flush();
        } else if (piece.empty() || sc::length(pt - piece.back()) > .0001f) {
          piece.push_back(pt);
        }
      }
      flush();
    }
    // 两条动态流共用固定的四边形拓扑。护栏等常驻模型仍使用完整顶点布局。
    solid_->flat_quads = true;
    path_->flat_quads = true;
    dest.add(solid_);
    path_->transparent = true;
    dest.add(path_, {}, 10000);
  }
};

sc::MeshPtr Builder::rail_mesh() {
  auto mesh = std::make_shared<sc::Mesh>();
  constexpr Point a { -.5f, -.5f, -.5f }, b { .5f, -.5f, -.5f };
  constexpr Point c { .5f, -.5f, .5f }, d { -.5f, -.5f, .5f }, up { 0, 1, 0 };
  quad(*mesh, a + up, d + up, c + up, b + up, sc::rgba(0xffffff));
  quad(*mesh, a, b, c, d, sc::rgba(0x62728d));
  quad(*mesh, a, a + up, b + up, b, sc::rgba(0x90a0b8));
  quad(*mesh, c, c + up, d + up, d, sc::rgba(0x90a0b8));
  quad(*mesh, b, b + up, c + up, c, sc::rgba(0x71829e));
  quad(*mesh, d, d + up, a + up, a, sc::rgba(0x71829e));
  return mesh;
}

void Builder::guardrail(
  sc::Frame &dest,
  const std::span<const Point> points,
  const float width,
  const bool dark
) {
  constexpr std::size_t kMaxParts = 4096;
  constexpr float kSpacing = .24f;
  if (points.size() < 2 || !(width > 0 && width <= 1) || rail_parts_ >= kMaxParts) {
    return;
  }
  static const auto kRail = rail_mesh();
  const auto add =
    [&](const Point center, const Point across, const float height, const Point along) {
      if (rail_parts_ < kMaxParts) {
        auto part = sc::Instance::basis(center, across, { 0, height, 0 }, along);
        part.tint = sc::rgba(dark ? 0xb8cdea : 0xf1f7ff);
        dest.add(kRail, part);
        ++rail_parts_;
      }
    };
  const auto post = [&](const Point base, const bool main) {
    const float w = main ? width : width * .45f;
    add(base + Point { 0, .5f, 0 }, { w, 0, 0 }, main ? 1.f : .64f, { 0, 0, w });
    if (main) {
      add(base + Point { 0, .035f, 0 }, { .18f, 0, 0 }, .07f, { 0, 0, .18f });
    }
  };
  // 沿整条折线累计间距，避免密集采样时每个测点都生成一根立柱。
  post(points.front(), true);
  float next = kSpacing;
  unsigned index = 1;
  for (std::size_t i = 1; i < points.size() && rail_parts_ < kMaxParts; ++i) {
    const auto a = points[i - 1], b = points[i], axis = b - a;
    const auto len = sc::length(axis);
    const auto side = lateral(axis) * width;
    for (const float y : { .18f, .82f }) {
      add((a + b) * .5f + Point { 0, y, 0 }, side, .065f, axis);
    }
    while (next < len && rail_parts_ < kMaxParts) {
      const auto base = a + axis * (next / len);
      const bool main = index % 10 == 0;
      // 远处只保留主柱，细杆投影不足一像素时容易闪烁。
      if (
        (main || sc::length(base - dest.camera.eye) < 38.f)
        && (i + 1 < points.size() || len - next > width)
      ) {
        post(base, main);
      }
      ++index;
      next += kSpacing;
    }
    next -= len;
  }
  post(points.back(), true);
}

} // namespace deepal::sr::road

export namespace deepal::sr {

inline void draw_road(yuri::graphics::scene::Frame &dest, const SceneFrame &frame, bool dark) {
  road::Builder().build(dest, frame, dark);
}

} // namespace deepal::sr
