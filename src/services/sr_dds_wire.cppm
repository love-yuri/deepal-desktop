// 本车机版本的无键通知类型。只定义 DataReader 所需布局，不注册 RPC 类型。
export module deepal.services.sr_dds_wire;

import std;
import deepal.services.sr_data_source;
import deepal.services.sr_frame;

export namespace deepal::sr::wire {

using Span = std::span<const std::uint8_t>;

constexpr std::array streams { Stream::objects, Stream::road, Stream::lights, Stream::tips };

constexpr std::uint32_t selector(Stream stream) {
  switch (stream) {
    case Stream::objects: return 0x05c48001;
    case Stream::road: return 0x05b88004;
    case Stream::lights: return 0x05b98002;
    case Stream::tips: return 0x05ba8002;
    default: return 0;
  }
}

// 按本版 libddsc 的 ADR / JEQ4 / RTS 编码，偏移量是内存布局，不是网络字节偏移。
// 通知由 24 字节头、判别联合和 DDSData_Msg 组成。地图道路与普通道路共用类型。
constexpr auto notification_ops(Stream stream) {
  constexpr std::uint32_t ext = 0x010d0000, bytes = 0x01080100, byte = 0x01010000, i32 = 0x01030004,
                          u32 = 0x01030000, choice = 0x0109030e, branch = 0x080a0000,
                          otherwise = 0x08010000, string = 0x01050000, f64 = 0x01040002,
                          sequence = 0x01070100;
  std::array<std::uint32_t, 60> code {};
  unsigned n = 0;
  auto emit = [&](std::initializer_list<std::uint32_t> words) {
    for (auto x : words) {
      code[n++] = x;
    }
  };
  emit({ ext, 0, 0x30007, ext, 24, 0x30021, 0 });
  emit({ ext, 0, 0x30004, 0 });
  emit({ ext, 0, 0x30007, ext, 16, 0x30011, 0 });
  emit({ bytes, 0, 12, ext, 12, 0x30004, 0 });
  emit({ bytes, 0, 3, byte, 3, 0 });
  emit({ i32, 0, u32, 4, 0 });
  if (stream == Stream::road) {
    emit({ choice, 0, 3, 0x100004, branch | 13, 0x05b88002, 8, 0 });
  } else {
    emit({ choice, 0, 2, 0xc0004 });
  }
  emit({ branch | 9, selector(stream), 8, 0, otherwise, 0, 8, 0, 0 });
  emit({ string, 0, f64, 8, sequence, 16, 0 });
  return code;
}

inline void require(bool valid, const char *reason = "消息字段截断") {
  if (!valid) {
    throw std::runtime_error(reason);
  }
}

struct Notification {
  std::string_view topic;
  double timestamp = 0;
  Span payload;
};

inline Notification unwrap(Stream stream, Span raw) {
  require(raw.size() >= 4 && raw[0] == 0 && selector(stream), "无效的 CDR 消息头");
  const auto kind = raw[1];
  require(kind == 0 || kind == 1 || kind == 6 || kind == 7, "仅支持 plain CDR 和 plain CDR2");
  const bool le = (kind & 1) != 0;
  const auto data = raw.subspan(4);
  std::size_t offset = 0;
  auto take = [&](std::size_t n, std::size_t alignment = 1) {
    offset = (offset + alignment - 1) & ~(alignment - 1);
    require(offset <= data.size() && n <= data.size() - offset);
    const auto bytes = data.subspan(offset, n);
    offset += n;
    return bytes;
  };
  auto word = [&] {
    std::uint32_t v;
    std::memcpy(&v, take(4, 4).data(), 4);
    return le ? v : std::byteswap(v);
  };
  take(24);
  require(word() == selector(stream), "通知类型与订阅不匹配");
  const auto len = word();
  require(len && len <= 65536, "无效的通知内嵌 Topic");
  const auto topic = take(len);
  require(!topic.back() && std::ranges::count(topic, 0) == 1, "通知内嵌 Topic 未正确终止");
  std::uint64_t bits;
  std::memcpy(&bits, take(8, kind >= 6 ? 4 : 8).data(), 8);
  const auto payload = take(word());
  // 实车样本在 payload 后先对齐到 4 字节，再带 72 字节全零尾块。
  // 原厂读端同样只按类型读取已知字段并忽略尾部，不解码、不校验这段扩展区。
  return { { reinterpret_cast<const char *>(topic.data()), len - 1 },
           std::bit_cast<double>(le ? bits : std::byteswap(bits)),
           payload };
}

// 与原厂接收器一致，只有 10 / 13 / 16 位绝对时间给出微秒解释。
// 原始 double 保留于 CDR 包，不用推算值计算单向延迟。
inline std::optional<Time> timestamp_us(double x) {
  if (x >= 1.e9 && x < 1.e10) {
    return Time(std::round(x * 1.e6));
  }
  if (x >= 1.e12 && x < 1.e13) {
    return Time(std::round(x * 1.e3));
  }
  if (x >= 1.e15 && x < 1.e16) {
    return Time(std::round(x));
  }
  return {};
}

struct Field {
  unsigned number = 0, wire = 0;
  std::uint64_t bits = 0;
  Span data;

  Span message() const {
    require(wire == 2, "应为消息");
    return data;
  }

  unsigned integer() const {
    require(wire == 0 && bits <= 0xffffffff, "应为 uint32");
    return unsigned(bits);
  }

  float scalar() const {
    require(wire == 5, "应为 float");
    return std::bit_cast<float>(std::uint32_t(bits));
  }

  double precision() const {
    require(wire == 1, "应为 double");
    return std::bit_cast<double>(bits);
  }
};

// 字段头、标量及 packed repeated uint64 共用同一套截断和溢出检查。
inline std::uint64_t varint(Span &data) {
  std::uint64_t v = 0;
  for (unsigned i = 0; i < 10; ++i) {
    require(!data.empty());
    const auto b = data.front();
    data = data.subspan(1);
    require(i < 9 || b <= 1, "protobuf 变长整数越界");
    v |= std::uint64_t(b & 127) << (7 * i);
    if (b < 128) {
      break;
    }
  }
  return v;
}

// 只遍历已知路径，未知字段按 wire type 跳过。子消息不分配、不递归猜测。
template <class Callback>
void fields(Span data, Callback callback) {
  auto take = [&](std::uint64_t n) {
    require(n <= data.size());
    Span bytes = data.first(std::size_t(n));
    data = data.subspan(std::size_t(n));
    return bytes;
  };
  while (!data.empty()) {
    const auto tag = varint(data);
    require(tag >= 8 && tag <= 0xffffffff, "protobuf 字段号非法");
    Field f { unsigned(tag >> 3), unsigned(tag & 7) };
    switch (f.wire) {
      case 0: f.bits = varint(data); break;
      case 1: std::memcpy(&f.bits, take(8).data(), 8); break;
      case 2: f.data = take(varint(data)); break;
      case 5: std::memcpy(&f.bits, take(4).data(), 4); break;
      default: throw std::runtime_error("不支持该 protobuf wire type");
    }
    callback(f);
  }
}

} // namespace deepal::sr::wire
