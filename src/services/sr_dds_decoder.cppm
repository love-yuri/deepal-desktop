// 解码车端 DDS 的目标、道路、信号灯和智驾提示，只读取已确认的字段。
export module deepal.services.sr_dds_decoder;

import std;
import deepal.services.sr_frame;
import deepal.services.sr_data_source;
import deepal.services.sr_dds_wire;

export namespace deepal::sr {

struct Calibration {
  // 本版 GroundMarkController 对四角和停止线均取 (-pos_y, 高度, pos_x)。
  // 换到未核对的协议时仍可显式关闭路面图元。
  enum class Surface { unverified, left_positive, right_positive };
  Surface surface = Surface::left_positive;
  // 限速必须同时具备单位换算和有效状态，不借用 ACC 设定速度。
  std::optional<float> limit_to_kmh;          // 每档对应的 km/h
  std::optional<unsigned> valid_limit_status; // 允许补显的状态码
};

/**
 * 只对核对过的车机启用道路限速换算，未知车型仍可使用其余感知图层。
 * @param model 车机型号
 * @return 该车型的感知解码参数
 */
constexpr Calibration calibration_for_model(const std::string_view model) {
  if (model == "C518") {
    return { .limit_to_kmh = 5.f, .valid_limit_status = 1u };
  }
  return {};
}

struct Decoded {
  std::optional<double> timestamp;
  std::optional<float> limit_candidate;
  std::optional<unsigned> limit_status;
  SceneFrame frame;
};

} // namespace deepal::sr

namespace deepal::sr::wire {

/**
 * 将 C518 感知坐标换到以自车车身中心为原点的地面坐标。
 * @param forward 相对车端原点的纵距，向前为正，单位为米
 * @param left 相对车端原点的横距，向左为正，单位为米
 * @return 与居中车模共用的渲染坐标
 */
constexpr Point scene_point(const float forward, const float left) {
  // 原车 zhuche/CarBounds 中心在根节点前方 1.385 米。GLB 已居中，不能再以根节点为车心。
  constexpr float kBodyCenter = 1.385f;
  return { -left, 0, kBodyCenter - forward };
}

/**
 * 按原厂 ObstacleType 和场景模型表选择车型，保留原始类型供上层区分。
 * @param type ADObjfusion 的 objx_type
 * @return 已有对应模型的目标类别，未支持的类型返回未知
 */
constexpr Kind classify(const unsigned type) {
  switch (type) {
    case 1: return Kind::Sedan;
    case 28: return Kind::MiniCar;
    case 2: return Kind::Suv;
    case 29: return Kind::Van;
    case 3:
    case 31: return Kind::Truck;
    case 4:
    case 42: return Kind::Bus;
    case 32: return Kind::LargeBus;
    case 33: return Kind::LargeTruck;
    case 5: return Kind::TwoWheeler;
    case 19: return Kind::Scooter;
    case 7: return Kind::Person;
    case 10: return Kind::Cone;
    case 27: return Kind::Rider;
    default: return Kind::Unknown;
  }
}

/**
 * 解码一个融合目标，将车端前正、左正坐标转换到渲染坐标系。
 * @param data ADObjfusion 消息
 * @param out 目标所属的感知帧
 * @throws std::runtime_error 字段损坏或目标数超限
 */
void object(const Span data, Decoded &out) {
  require(out.frame.targets.size() < 16384, "目标解码预算不足");
  auto &v = out.frame.targets.emplace_back();
  // proto3 可以省略为零的标量。正前方同向车可能只编码纵距。
  float lon = 0, lat = 0;
  v.yaw = 0;
  fields(data, [&](const Field f) {
    switch (f.number) {
      case 6: v.id = f.integer(); break;
      case 7:
        v.source_type = f.integer();
        v.kind = classify(*v.source_type);
        break;
      case 10: v.yaw = f.scalar(); break;
      case 11: lon = f.scalar(); break;
      case 12: lat = f.scalar(); break;
      case 18: v.length = f.scalar(); break;
      case 19: v.width = f.scalar(); break;
      case 28:
        if (f.integer() <= 1) {
          v.brake = bool(f.integer());
        }
        break;
      default: break;
    }
  });
  // 必须在原始坐标下排除空目标，避免平移把 (0, 0) 变成有效位置。
  if (lat != 0 || lon != 0) {
    v.position = scene_point(lon, lat);
  }
  // 尺寸仅用于诊断，异常值按缺失处理，不影响位置和分类有效的目标。
  if (v.length && !(*v.length >= .04f && *v.length <= 60.f)) {
    v.length.reset();
  }
  if (v.width && !(*v.width >= .04f && *v.width <= 60.f)) {
    v.width.reset();
  }
}

std::optional<Point> point(Span data, bool track = false, bool flip = false) {
  // PointM / TrackPointM 是 proto3。点消息存在时，未编码的标量坐标取零。
  // 轨迹可从自车原点开始，路面空占位点则不能用来补角或连接两段线。
  double x = 0, y = 0;
  bool has_axis = false;
  fields(data, [&](Field f) {
    if (f.number == 1) {
      (track ? x : y) = f.precision();
      has_axis = true;
    }
    if (f.number == 2) {
      (track ? y : x) = f.precision();
      has_axis = true;
    }
  });
  if ((!has_axis && !track) || !(std::abs(x) <= 5000 && std::abs(y) <= 5000)) {
    return {};
  }
  return scene_point(float(x), float(flip ? -y : y));
}

using LineIndex = std::unordered_map<std::uint64_t, std::optional<std::size_t>>;

void polyline(Span data, Decoded &out, bool track, LineIndex &index) {
  Marking m;
  unsigned type = 0, color = 0;
  std::uint64_t id = 0;
  std::optional<std::uint64_t> count;
  std::vector<std::size_t> breaks;
  std::size_t points = 0;
  fields(data, [&](Field f) {
    if (f.number == 1) {
      require(++points <= 131072, "单线点数超出解析预算");
      if (auto p = point(f.message(), track)) {
        m.points.push_back(*p);
      } else {
        breaks.push_back(m.points.size());
      }
    } else if (track && f.number == 2) {
      require(f.wire == 0);
      count = f.bits;
    } else if (!track) {
      if (f.number == 2) {
        type = f.integer();
      }
      if (f.number == 3) {
        color = f.integer();
      }
      if (f.number == 4) {
        require(f.wire == 0);
        id = f.bits;
      }
    }
  });
  // 先登记 ID。即使同名的另一条线因坏点被过滤，本帧的引用仍有歧义。
  std::optional<std::size_t> *reference = nullptr;
  if (id) {
    auto [it, unique] = index.try_emplace(id);
    if (unique) {
      reference = &it->second;
    } else {
      it->second.reset();
    }
  }
  if (m.points.size() < 2 || (track && (!breaks.empty() || (count && *count != points)))) {
    return;
  }
  if (track) {
    m.kind = Mark::path;
    m.ink = Ink::blue;
    m.width = 1.45f;
  } else {
    // LineM.lane_type 无 presence，编码省略和显式 0 都是实线。
    // 宽度取自本版 tbbaseroadline 的单线宽度，双线由渲染器分别绘制。
    m.width = .15f;
    switch (type) {
      case 0:
      case 19:
      case 21:
      case 22:
      case 25: m.kind = Mark::solid; break;
      case 1:
      case 24: m.kind = Mark::dashed; break;
      case 2: m.kind = Mark::double_dashed; break;
      case 3: m.kind = Mark::dashed_solid; break;
      case 4: m.kind = Mark::solid_dashed; break;
      case 5: m.kind = Mark::double_solid; break;
      case 11: // Road_Edge，保留地面边界，不当作白实线
        m.kind = Mark::solid;
        m.ink = Ink::grey;
        m.width = .4f;
        break;
      case 12:
        m.kind = Mark::guardrail;
        m.ink = Ink::grey;
        m.width = .08f;
        break;
      case 13:
      case 14:
        m.kind = type == 13 ? Mark::curb : Mark::wall;
        m.ink = Ink::grey;
        m.width = .19f;
        break;
      default: return;
    }
    if (m.ink != Ink::grey) {
      // 形状有效但未报颜色时按原厂基础线材质显示，明确的未知枚举不猜测。
      switch (color) {
        case 0:
        case 1: m.ink = Ink::white; break;
        case 2: m.ink = Ink::yellow; break;
        case 3: m.ink = Ink::white_yellow; break;
        default: return;
      }
    }
  }
  auto &lines = out.frame.markings;
  const auto first = lines.size();
  // 遇到非有限/越界点仅断开该处，不跨缺口连线。规划轨迹仍须完整。
  std::size_t begin = 0;
  const auto add = [&](std::size_t end) {
    if (end - begin < 2) {
      return;
    }
    auto range = std::span<const Point>(m.points).subspan(begin, end - begin);
    if (std::ranges::none_of(range, [&](Point p) {
          return length(p - range.front()) > .0001f;
        })) {
      return;
    }
    require(lines.size() < 4096, "道路图元超出解析预算");
    if (breaks.empty()) {
      lines.push_back(std::move(m));
    } else {
      lines.push_back({ m.kind, m.ink, m.width, { range.begin(), range.end() } });
    }
    lines.back().line_id = id;
  };
  for (auto end : breaks) {
    add(end);
    begin = end;
  }
  add(m.points.size());
  if (lines.size() == first) {
  } else if (reference && breaks.empty()) {
    *reference = first;
  }
}

// 本版 tbgroundmarkcfg 的 GroundMark 编号。22 是禁止掉头，不能画成允许掉头。
void arrows(unsigned type, Point bottom, Point top, Point right, Decoded &out) {
  enum : unsigned { forward = 1, left = 2, turn_right = 4, u_left = 8, u_right = 16 };

  constexpr unsigned directions[] {
    0,
    forward,
    left,
    turn_right,
    u_left,
    u_right,
    forward | left,
    forward | turn_right,
    forward | u_left,
    forward | u_right,
    u_left | u_right,
    left | u_left,
    turn_right | u_right,
    left | u_right,
    turn_right | u_left,
    left | forward | turn_right,
    left | forward | u_right,
    turn_right | forward | u_left,
    u_left | forward | u_right,
    left | turn_right,
    0,
    0,
    0,
    forward | left | u_left
  };
  const auto axis = top - bottom;
  const float stem = std::min({ .24f, length(right) * .20f, length(axis) * .08f });
  auto add = [&](std::initializer_list<Point> points) {
    require(out.frame.markings.size() < 4096, "道路图元超出解析预算");
    out.frame.markings.push_back({ Mark::arrow, Ink::white, stem, points });
  };
  if (type == 20 || type == 21) {
    const auto offset = right * (type == 20 ? -1.f : 1.f);
    add({ bottom - offset * .5f, bottom + axis * .38f - offset * .5f, top + offset * .65f });
    return;
  }
  if (type >= std::size(directions) || !directions[type]) {
    return;
  }
  const auto flags = directions[type];
  if (flags & forward) {
    add({ bottom, top });
  }
  for (float sign : { -1.f, 1.f }) {
    const auto side = right * sign;
    if (flags & (sign < 0 ? left : turn_right)) {
      const auto bend = bottom + axis * ((flags & (u_left | u_right)) ? .33f : .61f);
      if (flags & forward) {
        add({ bend, bend + side });
      } else {
        add({ bottom, bend, bend + side });
      }
    }
    if (flags & (sign < 0 ? u_left : u_right)) {
      const auto bend = bottom + axis * .76f;
      add(
        { bottom,
          bend,
          bend + axis * .09f + side * .16f,
          bend + axis * .09f + side * .64f,
          bend + side * .8f,
          bend + side * .8f - axis * .26f }
      );
    }
  }
}

void surface(Field item, Decoded &out, Calibration::Surface rule) {
  using Surface = Calibration::Surface;
  if (rule == Surface::unverified) {
    return;
  }
  const bool flip = rule == Surface::right_positive;
  const auto message = item.message();
  if (item.number == 5) {
    std::optional<Point> left, right;
    fields(message, [&](Field p) {
      if (p.number == 2 || p.number == 3) {
        (p.number == 2 ? left : right) = point(p.message(), false, flip);
      }
    });
    if (left && right && length(*left - *right) > .1f && length(*left - *right) <= 200.f) {
      out.frame.markings.push_back({ Mark::stop, Ink::white, .33f, { *left, *right } });
    }
    return;
  }
  Span corners = message;
  unsigned arrow = 0;
  if (item.number == 8) {
    corners = {};
    fields(message, [&](Field f) {
      if (f.number == 1) {
        corners = f.message();
      }
      if (f.number == 2) {
        arrow = f.integer();
      }
    });
  }
  std::array<std::optional<Point>, 4> p;
  fields(corners, [&](Field f) {
    if (f.number <= 4) {
      p[f.number - 1] = point(f.message(), false, flip);
    }
  });
  if (std::ranges::any_of(p, [](const auto &v) {
        return !v;
      })) {
    return;
  }
  // TopPoints 的字段顺序为左上、左下、右上、右下。按轮廓检查四角，
  // 防止重合、交叉或退化的占位数据生成穿过路口的条纹。
  const std::array<Point, 4> quad { *p[1], *p[3], *p[2], *p[0] };
  float winding = 0;
  for (unsigned i = 0; i < 4; ++i) {
    const auto a = quad[(i + 1) % 4] - quad[i];
    const auto b = quad[(i + 2) % 4] - quad[(i + 1) % 4];
    const auto turn = a.x * b.z - b.x * a.z;
    if (length(a) < .1f || length(a) > 200.f || std::abs(turn) < .01f || turn * winding < 0) {
      return;
    }
    winding = turn;
  }
  const auto top = (*p[0] + *p[2]) * .5f, bottom = (*p[1] + *p[3]) * .5f;
  const auto right = (*p[2] + *p[3] - *p[0] - *p[1]) * .25f;
  const float width = 2 * length(right);
  const auto depth = length(top - bottom);
  if (!(width > .1f && depth > .1f) || (item.number == 8 && (width > 20 || depth > 20))) {
    return;
  }
  auto &lines = out.frame.markings;
  if (item.number == 6) {
    lines.push_back(
      { Mark::zebra, Ink::white, depth, { quad.begin(), quad.end() }, 0, .48f, .52f }
    );
    return;
  }
  arrows(arrow, bottom, top, right, out);
}

// RoadFace 只给出左右两侧的 LineM ID。按投影距离在两边共有的区间内取截面，
// 不假定两边同点数、同方向或等间距，也不在缺失边界时推算路宽。
bool pavement(Span data, SceneFrame &frame, const LineIndex &index, std::size_t &budget) {
  std::array<std::vector<Point>, 2> sides;
  bool complete = true;
  fields(data, [&](Field f) {
    if (f.number > 2) {
      return;
    }
    auto &side = sides[f.number - 1];
    const auto append = [&](std::uint64_t id) {
      const auto it = index.find(id);
      if (it == index.end() || !it->second) {
        complete = false;
        return;
      }
      const auto &line = frame.markings[*it->second].points;
      if (!complete || line.size() > budget) {
        complete = false;
        return;
      }
      budget -= line.size();
      // 同侧多个 ID 只有确实首尾相接时才合并。
      if (!side.empty() && length(side.back() - line.front()) > .1f) {
        complete = false;
        return;
      }
      side.insert(side.end(), line.begin() + (side.empty() ? 0 : 1), line.end());
    };
    if (f.wire == 0) {
      append(f.bits);
    } else {
      auto ids = f.message();
      while (!ids.empty()) {
        append(varint(ids));
      }
    }
  });
  auto &[left, right] = sides;
  if (!complete || left.size() < 2 || right.size() < 2) {
    return false;
  }
  const auto axis = left.back() - left.front();
  const auto distance = length(axis);
  if (distance < .1f) {
    return false;
  }
  const auto along = [&](Point p) {
    return (p.x * axis.x + p.z * axis.z) / distance;
  };
  if (along(right.front()) > along(right.back())) {
    std::ranges::reverse(right);
  }
  for (auto &side : sides) {
    if (!std::ranges::is_sorted(side, {}, along)) {
      return false;
    }
  }
  const float end = std::min(along(left.back()), along(right.back()));
  float at = std::max(along(left.front()), along(right.front()));
  if (end - at < .1f) {
    return false;
  }
  Pavement strip;
  std::array<std::size_t, 2> next { 1, 1 };
  float last_width = 0;
  while (true) {
    auto &section = strip.sections.emplace_back();
    float advance = end;
    for (unsigned s = 0; s < 2; ++s) {
      const auto &line = sides[s];
      auto &i = next[s];
      while (i + 1 < line.size() && along(line[i]) <= at) {
        ++i;
      }
      const auto a = line[i - 1], b = line[i];
      const float step = along(b) - along(a);
      if (step <= 0) {
        return false;
      }
      section[s] = a + (b - a) * ((at - along(a)) / step);
      advance = std::min(advance, along(b));
    }
    const auto span = section[1] - section[0];
    const auto width = (span.z * axis.x - span.x * axis.z) / distance;
    if (std::abs(width) < .3f || std::abs(width) > 120.f || width * last_width < 0) {
      return false;
    }
    last_width = width;
    if (at >= end) {
      break;
    }
    at = advance;
  }
  frame.surfaces.push_back(std::move(strip));
  return true;
}

void road(Span data, Decoded &out, const Calibration &calibration) {
  LineIndex index;
  std::vector<Span> faces;
  unsigned lines = 0;
  fields(data, [&](Field f) {
    require(out.frame.markings.size() < 4095, "道路图元超出解析预算");
    switch (f.number) {
      case 1:
        require(++lines <= 4096, "道路边线数量超出解析预算");
        polyline(f.message(), out, false, index);
        break;
      case 3: polyline(f.message(), out, true, index); break;
      case 5:
      case 6:
      case 8: surface(f, out, calibration.surface); break;
      case 9:
        require(faces.size() < 4096, "路面数量超出解析预算");
        faces.push_back(f.message());
        break;
      default: break;
    }
  });
  // protobuf 不保证字段顺序。等 LineM 收齐再解引用，限制重复引用的总工作量。
  std::size_t budget = 131072;
  for (auto face : faces) {
    pavement(face, out.frame, index, budget);
  }
}

void lights(Span data, Decoded &out) {
  std::optional<unsigned> color;
  fields(data, [&](Field branch) {
    if (branch.number == 3) {
      fields(branch.message(), [&](Field f) {
        if (f.number == 2) {
          color = f.integer();
        }
      });
    }
  });
  out.frame.signals.clear();
  if (color && *color >= 1 && *color <= 3) {
    out.frame.signals.push_back(Signal(*color));
  }
}

void tips(Span data, Decoded &out, const Calibration &calibration) {
  fields(data, [&](Field branch) {
    if (branch.number == 8) {
      fields(branch.message(), [&](Field f) {
        if (f.number == 1) {
          out.limit_candidate = f.scalar();
        }
        if (f.number == 5) {
          out.limit_status = f.integer();
        }
      });
    }
  });
  if (
    !out.limit_candidate || !out.limit_status || !calibration.limit_to_kmh
    || out.limit_status != calibration.valid_limit_status
  ) {
    return;
  }
  // LAS_TSRHostSpdLimit 用浮点字段承载整数档位。原厂只显示 1–32，不能将异常值取整补显。
  const float code = *out.limit_candidate;
  if (code >= 1 && code <= 32 && std::trunc(code) == code) {
    const float limit = code * *calibration.limit_to_kmh;
    if (limit >= 1 && limit <= 400) {
      out.frame.limit_kmh = unsigned(std::lround(limit));
    }
  }
}

} // namespace deepal::sr::wire

export namespace deepal::sr {

inline Decoded decode(const Packet &packet, const Calibration &calibration = {}) {
  Decoded out;
  if (packet.encoding == Encoding::normalized) {
    out.frame = std::get<SceneFrame>(packet.body);
    return out;
  }
  wire::require(wire::selector(packet.stream) != 0, "不支持该通知类型");
  auto &f = out.frame;
  f.received_us = packet.arrival;
  wire::Span data = std::get<Bytes>(packet.body);
  if (packet.encoding == Encoding::cdr) {
    const auto msg = wire::unwrap(packet.stream, data);
    data = msg.payload;
    out.timestamp = msg.timestamp;
    f.measured_us = wire::timestamp_us(msg.timestamp);
  }
  if (!f.measured_us && packet.dds_timestamp_ns && *packet.dds_timestamp_ns > 0) {
    f.measured_us = *packet.dds_timestamp_ns / 1000;
  }
  wire::fields(data, [&](wire::Field x) {
    if (x.number != 1) {
      return;
    }
    const auto value = x.message();
    switch (packet.stream) {
      case Stream::objects: wire::object(value, out); break;
      case Stream::road: wire::road(value, out, calibration); break;
      case Stream::lights: wire::lights(value, out); break;
      case Stream::tips: wire::tips(value, out, calibration); break;
      default: break;
    }
  });
  return out;
}

} // namespace deepal::sr
