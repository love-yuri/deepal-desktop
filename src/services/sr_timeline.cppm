// 以本机收包时刻对齐各独立流，不把车端时间戳与本机单调钟相减。
export module deepal.services.sr_timeline;

import std;
import deepal.services.sr_frame;
import deepal.services.sr_data_source;

export namespace deepal::sr {

enum class Connection { waiting, running, interrupted };
// 10 Hz 主流刚好一帧。高频流逐步缩短插值时间，绝不外推未观测的目标。
inline constexpr Time default_buffer_us = 100000;

struct StreamStats {
  std::uint64_t accepted = 0, duplicates = 0, reordered = 0, rewinds = 0, gaps = 0;
};

class Timeline {
  struct Layer {
    std::optional<SceneFrame> previous, current;
    StreamStats stats;
    Time interval = 0; // 实际相邻到达间隔，区别于插值起点至样本的时间
    unsigned restart_candidates = 0;
    std::optional<Time> candidate_time;
  };

  std::array<Layer, std::size_t(Stream::count)> layers_;
  Stream main_ = Stream::scene;
  Time timeout_ = 1000000, buffer_ = default_buffer_us;
  static constexpr Time max_gap = 320000;

  static float blend(const Layer &l, Time now, Time delay) {
    if (!l.previous || !delay) {
      return 1;
    }
    const auto a = l.previous->received_us, b = l.current->received_us;
    if (b <= a || b - a > max_gap) {
      return 1;
    }
    // 降频或短暂丢包时从已呈现的上一位置平滑追赶，禁止到包瞬间先跳过一段。
    // 提前到包时保留还没完成的部分，每帧收回 1/8 的多余等待，避免突然加速。
    const auto span = std::min(delay, b - a - std::max<Time>(0, b - a - l.interval) / 8);
    return std::clamp(float(now - b) / float(span), 0.f, 1.f);
  }

  static Point interpolate(Point a, Point b, float t) {
    return a + (b - a) * t;
  }

  static void roads(SceneFrame &dst, const SceneFrame &src, const SceneFrame *old, float k) {
    dst.markings = src.markings;
    dst.surfaces = src.surfaces;
    dst.tunnel = src.tunnel;
    if (!old || k >= 1) {
      return;
    }
    const auto nearby = [](Point p, Point q) {
      return valid(p) && valid(q) && length(p - q) < 4.5f;
    };
    if (old->markings.size() == src.markings.size()) {
      for (std::size_t i = 0; i < dst.markings.size(); ++i) {
        auto &b = dst.markings[i];
        const auto &a = old->markings[i];
        // 报文里的线序会变化。仅在同一 ID 且整组点都连续时插值，
        // 不能把相邻两条线叠在一起或只移动横道的一部分角点。
        if (a.kind != b.kind || a.ink != b.ink || a.line_id != b.line_id
            || !std::ranges::equal(a.points, b.points, nearby)) {
          continue;
        }
        if (b.kind == Mark::zebra && b.points.size() == 4) {
          const auto reversed = [&](unsigned j) {
            return dot(a.points[j] - a.points[0], b.points[j] - b.points[0]) <= 0;
          };
          if (reversed(1) || reversed(3)) {
            continue;
          }
        }
        for (std::size_t j = 0; j < b.points.size(); ++j) {
          b.points[j] = interpolate(a.points[j], b.points[j], k);
        }
        const float cycle = b.dash + b.gap;
        if (cycle > .001f) {
          b.phase = a.phase + k * std::remainder(b.phase - a.phase, cycle);
        }
      }
    }
    if (old->surfaces.size() == src.surfaces.size()) {
      for (std::size_t i = 0; i < src.surfaces.size(); ++i) {
        const auto &a = old->surfaces[i].sections;
        auto &b = dst.surfaces[i].sections;
        if (std::ranges::equal(a, b, [&](const auto &p, const auto &q) {
              return nearby(p[0], q[0]) && nearby(p[1], q[1]);
            })) {
          for (std::size_t j = 0; j < b.size(); j++) {
            for (int p = 0; p < 2; p++) {
              b[j][p] = interpolate(a[j][p], b[j][p], k);
            }
          }
        }
      }
    }
  }

  static void objects(
    SceneFrame &dst,
    const SceneFrame &src,
    const SceneFrame *old,
    float k,
    bool carry_unconfirmed = false
  ) {
    dst.sequence = src.sequence;
    dst.received_us = src.received_us;
    dst.measured_us = src.measured_us;
    const bool continuous =
      old && src.received_us > old->received_us && src.received_us - old->received_us <= max_gap;
    std::unordered_map<std::uint32_t, const Target *> prior;
    if (continuous) {
      prior.reserve(old->targets.size());
      for (const auto &v : old->targets) {
        if (drawable(v)) {
          prior.emplace(*v.id, &v);
        }
      }
    }
    std::unordered_set<std::uint32_t> used;
    dst.targets.reserve(src.targets.size());
    for (auto v : src.targets) {
      if (!drawable(v) || !used.insert(*v.id).second) {
        continue;
      }
      if (continuous) {
        const auto it = prior.find(*v.id);
        const auto *p = it == prior.end() ? nullptr : it->second;
        const float limit = 1.5f + float(src.received_us - old->received_us) * .000068f;
        if (p && v.kind == p->kind && v.generation == p->generation
            && length(*v.position - *p->position) <= limit) {
          v.position = interpolate(*p->position, *v.position, k);
          if (p->yaw && v.yaw) {
            v.yaw = *p->yaw + delta_angle(*v.yaw, *p->yaw) * k;
          }
          v.pitch = std::lerp(p->pitch, v.pitch, k);
        } else if (!carry_unconfirmed) {
          continue; // 仅作下一次匹配的依据，不提前显示新 ID。
        }
      }
      dst.targets.push_back(v);
    }
  }

  static void speed(SceneFrame &frame, const SceneFrame *old, float k) {
    auto &v = frame.ego.speed_mps;
    if (v && (!std::isfinite(*v) || std::abs(*v) > 140)) {
      v.reset();
    }
    if (old && v && old->ego.speed_mps && std::abs(*old->ego.speed_mps) <= 140.f) {
      v = std::lerp(*old->ego.speed_mps, *v, k);
    }
  }

  // 将未走完的插值重定基准到下一包的到达时刻。原始样本和最新帧不做改写。
  static void rebase(Layer &l, Time now, Time delay) {
    const auto k = blend(l, now, delay);
    if (k >= 1.f) {
      return;
    }
    const auto &frame = *l.current;
    const auto &old = *l.previous;
    SceneFrame start;
    objects(start, frame, &old, k, true);
    roads(start, frame, &old, k);
    start.ego = frame.ego;
    speed(start, &old, k);
    start.received_us =
      old.received_us + Time(std::llround(double(k) * (frame.received_us - old.received_us)));
    l.current = std::move(start);
  }

public:
  explicit Timeline(Stream main = Stream::scene) : main_(main) {
  }

  const SceneFrame *latest(Stream s) const {
    const auto &cur = layers_[std::size_t(s)].current;
    return cur ? &*cur : nullptr;
  }

  Connection state(Time now) const {
    const auto *f = latest(main_);
    if (!f) {
      return Connection::waiting;
    }
    return now > f->received_us && now - f->received_us > timeout_ ?
             Connection::interrupted :
             Connection::running;
  }

  bool push(Stream stream, SceneFrame data) {
    if (stream >= Stream::count) {
      return false;
    }
    auto &l = layers_[std::size_t(stream)];
    auto &s = l.stats;
    auto &old = l.current;
    bool restart = old && data.received_us - old->received_us > timeout_;
    if (old) {
      if (data.received_us < old->received_us) {
        ++s.reordered;
        return false;
      }
      if (data.sequence && data.sequence == old->sequence) {
        ++s.duplicates;
        return false;
      }
      const bool order = data.sequence && data.sequence < old->sequence;
      const bool rewind =
        data.measured_us && old->measured_us && *data.measured_us < *old->measured_us;
      if (order || rewind) {
        if (order) {
          ++s.reordered;
        } else {
          ++s.rewinds;
        }
        // 单个倒退不能覆盖画面；源重启连续三个严格递增样本才接纳新纪元。
        const auto candidate = data.measured_us.value_or(data.received_us);
        if (l.candidate_time && candidate > *l.candidate_time) {
          ++l.restart_candidates;
        } else {
          l.restart_candidates = 1;
        }
        l.candidate_time = candidate;
        if (l.restart_candidates < 3) {
          return false;
        }
        restart = true;
      } else if (!restart && data.sequence > old->sequence && old->sequence
                 && data.sequence - old->sequence > 1) {
        s.gaps += data.sequence - old->sequence - 1;
      }
    }
    l.candidate_time.reset();
    l.restart_candidates = 0;
    if (restart || !old) {
      l.previous.reset();
      l.interval = 0;
    } else {
      const Time gap = data.received_us - old->received_us;
      if (gap > 0) {
        rebase(l, data.received_us, buffer_);
      }
      l.interval = gap;
      l.previous = std::move(l.current);
    }
    l.current = std::move(data);
    ++s.accepted;
    return true;
  }

  SceneFrame sample(Time now) const {
    SceneFrame result;
    for (std::size_t i = 0; i < layers_.size(); i++) {
      const auto &l = layers_[i];
      if (!l.current) {
        continue;
      }
      const auto &f = *l.current;
      if (now - f.received_us > timeout_) {
        continue;
      }
      const Stream s = Stream(i);
      const auto *previous = l.previous ? &*l.previous : nullptr;
      const float k = blend(l, now, buffer_);
      if (s == Stream::scene || s == Stream::objects) {
        objects(result, f, previous, k);
      }
      if (s == Stream::scene || s == Stream::road) {
        roads(result, f, previous, k);
      }
      if (s == Stream::scene || s == Stream::lights) {
        result.signals = f.signals;
      }
      if (s == Stream::scene || s == Stream::tips) {
        result.limit_kmh = f.limit_kmh;
      }
      if (s == Stream::scene || s == Stream::vehicle) {
        result.ego = f.ego;
        result.night = f.night;
        speed(result, previous, k);
      }
    }
    return result;
  }
};

} // namespace deepal::sr
