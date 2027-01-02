// Android ARM64。仅在车机包选择实时源并具备厂商配置时加载固定版本的 DDS C 库。
module;
#include <cstddef>
#ifdef __ANDROID__
#include <dlfcn.h>
#endif

export module deepal.services.sr_dds_reader;

import std;
import deepal.services.sr_data_source;
import deepal.services.sr_frame;
import deepal.services.sr_dds_wire;

export namespace deepal::sr::dds {

// 描述符布局和操作表依赖车端 DDS 库的 ABI，构建时校验库摘要。
struct Descriptor {
  std::uint32_t size = 72, alignment = 8, flags = 5, key_count = 0;
  const char *type = nullptr;
  const void *keys = nullptr;
  std::uint32_t op_count = 24;
  const std::uint32_t *ops = nullptr;
  const char *meta = "";
  std::array<std::uint64_t, 5> reserved {};
};

static_assert(sizeof(Descriptor) == 96 && offsetof(Descriptor, ops) == 40);

struct SampleInfo {
  std::uint32_t sample_state, view_state, instance_state;
  std::uint8_t valid;
  std::int64_t source_ns;
  std::uint64_t instance, publication;
  std::array<std::uint32_t, 5> counts;
};

static_assert(
  sizeof(SampleInfo) == 64 && offsetof(SampleInfo, valid) == 12
  && offsetof(SampleInfo, source_ns) == 16
);

constexpr unsigned domain_id = 5;
constexpr auto config_path = "/vendor/etc/b216_znxc.xml";

#ifdef __ANDROID__
class Reader {
  using Entity = std::int32_t;
  using Opaque = const void *;

  struct Library {
    // 导航全屏会销毁订阅，但读取线程仍在等待下次显示。线程清理回调执行前不能卸载 DDS 代码。
    void *handle = ::dlopen("libddsc.so", RTLD_NOW | RTLD_LOCAL | RTLD_NODELETE); // 进程内只读库

    Library() {
      if (!handle) {
        throw std::runtime_error("无法加载 libddsc.so");
      }
    }

    ~Library() {
      ::dlclose(handle);
    }

    template <class T>
    T resolve(const char *name) const {
      auto address = ::dlsym(handle, name);
      if (!address) {
        throw std::runtime_error(std::string("缺少只读接口 ") + name);
      }
      return reinterpret_cast<T>(address);
    }
  } lib_;

  // 完整符号白名单，不绑定 writer、RPC 或车辆控制接口。
  static constexpr auto any_state = 0x7fu;
  Entity (*create_domain_)(unsigned, const char *) =
    lib_.resolve<decltype(create_domain_)>("dds_create_domain");
  int (*lookup_)(unsigned, Entity *, std::size_t) =
    lib_.resolve<decltype(lookup_)>("dds_lookup_participant"); // 查询同进程已创建的参与者
  Entity (*participant_)(unsigned, Opaque, Opaque) =
    lib_.resolve<decltype(participant_)>("dds_create_participant");
  Entity (*topic_)(Entity, const Descriptor *, const char *, Opaque, Opaque) =
    lib_.resolve<decltype(topic_)>("dds_create_topic");
  void *(*qos_)() = lib_.resolve<decltype(qos_)>("dds_create_qos");
  void (*reliability_)(void *, int, std::int64_t) =
    lib_.resolve<decltype(reliability_)>("dds_qset_reliability");
  void (*history_)(void *, int, int) = lib_.resolve<decltype(history_)>("dds_qset_history");
  void (*ignore_local_)(void *, int) =
    lib_.resolve<decltype(ignore_local_)>("dds_qset_ignorelocal");
  void (*user_data_)(void *, const void *, std::uint32_t) =
    lib_.resolve<decltype(user_data_)>("dds_qset_userdata");
  void (*topic_data_)(void *, const void *, std::uint32_t) =
    lib_.resolve<decltype(topic_data_)>("dds_qset_topicdata");
  int (*get_guid_)(Entity, std::uint8_t *) = lib_.resolve<decltype(get_guid_)>("dds_get_guid");
  int (*get_qos_)(Entity, void *) =
    lib_.resolve<decltype(get_qos_)>("dds_get_qos"); // 当前参与者配置
  bool (*get_user_data_)(Opaque, void **, std::size_t *) =
    lib_.resolve<decltype(get_user_data_)>("dds_qget_userdata"); // 只查询已配置的身份长度
  int (*set_qos_)(Entity, Opaque) = lib_.resolve<decltype(set_qos_)>("dds_set_qos");
  void (*delete_qos_)(void *) = lib_.resolve<decltype(delete_qos_)>("dds_delete_qos");
  Entity (*reader_)(Entity, Entity, Opaque, Opaque) =
    lib_.resolve<decltype(reader_)>("dds_create_reader");
  int (*take_)(Entity, void **, unsigned, SampleInfo *, unsigned) =
    lib_.resolve<decltype(take_)>("dds_takecdr");
  unsigned (*size_)(Opaque) = lib_.resolve<decltype(size_)>("ddsi_serdata_size");
  void (*serialize_)(Opaque, std::size_t, std::size_t, void *) =
    lib_.resolve<decltype(serialize_)>("ddsi_serdata_to_ser");
  void (*release_)(void *) = lib_.resolve<decltype(release_)>("ddsi_serdata_unref");
  int (*remove_)(Entity) = lib_.resolve<decltype(remove_)>("dds_delete");
  unsigned (*count_ops_)(const unsigned *, unsigned, Opaque) =
    lib_.resolve<decltype(count_ops_)>("dds_stream_countops");

  std::array<Entity, wire::streams.size()> topics_ {};  // 本次打开的主题
  std::array<Entity, wire::streams.size()> readers_ {}; // 本次建立的订阅
  std::array<std::array<std::uint32_t, 60>, 4> ops_ {};
  std::array<Descriptor, 4> descriptors_ {};

  static int check(int code, std::string_view call, int minimum = 1) {
    if (code < minimum) {
      throw std::runtime_error(std::format("{} 失败 ({})", call, code));
    }
    return code;
  }

  /**
   * 复用进程内的 DDS 参与者，只有缺少车端身份时才补齐配置。
   * @param xml 车机的 DDS 域配置
   * @return 同进程导航和感知共用的参与者
   * @throws std::runtime_error 创建或配置参与者失败
   */
  Entity shared_participant(const std::string &xml) const;

public:
  Reader() = default;
  Reader(const Reader &) = delete;
  Reader &operator=(const Reader &) = delete;

  /** 释放本次创建的订阅和主题，保留进程共享的参与者和域。 */
  ~Reader();

  void open(const std::string &xml) {
    for (unsigned i = 0; i < wire::streams.size(); ++i) {
      const auto s = wire::streams[i];
      ops_[i] = wire::notification_ops(s);
      wire::require(
        count_ops_(ops_[i].data(), 0, nullptr) == (s == Stream::road ? 60u : 56u),
        "本机 DDS 类型支持版本不符"
      );
      descriptors_[i].type = endpoints[std::size_t(s)].type.data();
      descriptors_[i].ops = ops_[i].data();
    }
    const auto node = shared_participant(xml); // 参与者不随卡片隐藏而销毁
    std::unique_ptr<void, decltype(delete_qos_)> qos(qos_(), delete_qos_);
    wire::require(bool(qos), "无法分配读端 QoS");
    reliability_(qos.get(), 1, 10000000000LL);
    history_(qos.get(), 1, 0);
    ignore_local_(qos.get(), 0);
    // 与原厂 CaDdsSub 默认订阅一致，车端按该 TLV 决定通知频率与字段过滤。
    constexpr std::array<std::uint8_t, 12> topic_data { 2, 0, 8, 0, 1, 0, 0, 0, 0, 0, 0, 0 };
    topic_data_(qos.get(), topic_data.data(), std::uint32_t(topic_data.size()));
    for (unsigned i = 0; i < wire::streams.size(); ++i) {
      const auto &endpoint = endpoints[std::size_t(wire::streams[i])];
      topics_[i] = check(
        topic_(node, &descriptors_[i], endpoint.topic.data(), nullptr, nullptr), endpoint.topic
      );
      readers_[i] = check(reader_(node, topics_[i], qos.get(), nullptr), endpoint.type);
    }
  }

  bool take(unsigned i, Packet &packet) const {
    void *raw = nullptr;
    SampleInfo info {};
    const int count = check(take_(readers_[i], &raw, 1, &info, any_state), "读取 CDR", 0);
    std::unique_ptr<void, decltype(release_)> sample(raw, release_);
    if (!count || !info.valid || !raw) {
      return false;
    }
    packet.stream = wire::streams[i];
    packet.encoding = Encoding::cdr;
    packet.arrival = now_us();
    packet.dds_timestamp_ns = info.source_ns;
    const auto size = size_(raw);
    wire::require(size >= 4 && size <= (16u << 20) - 128, "CDR 样本大小超出解析预算");
    auto &bytes = packet.body.emplace<Bytes>(size);
    serialize_(raw, 0, size, bytes.data());
    return true;
  }
};

Reader::~Reader() {
  // 车端库会把同一参与者交给高德。删除父实体会一并撤掉导航端点，并可能卡住退出。
  for (const auto reader : readers_) {
    if (reader > 0) {
      remove_(reader);
    }
  }
  for (const auto topic : topics_) {
    if (topic > 0) {
      remove_(topic);
    }
  }
}

Reader::Entity Reader::shared_participant(const std::string &xml) const {
  Entity node = 0; // 导航先启动或卡片重新显示时，沿用已有参与者
  if (lookup_(domain_id, &node, 1) <= 0) {
    constexpr int kDomainExists = -4; // 重复创建域时返回 PRECONDITION_NOT_MET
    const auto domain = create_domain_(domain_id, xml.c_str()); // 显式加载车机配置
    if (domain != kDomainExists) {
      check(domain, "DDS 域");
    }
    // 导航可能刚完成初始化。若上次仅建域成功，仍需重试创建参与者。
    if (lookup_(domain_id, &node, 1) <= 0) {
      node = participant_(domain_id, nullptr, nullptr);
    }
  }
  check(node, "参与者");
  std::unique_ptr<void, decltype(delete_qos_)> qos(qos_(), delete_qos_); // 参与者 QoS
  wire::require(bool(qos), "无法分配参与者 QoS");
  wire::require(get_qos_(node, qos.get()) >= 0, "读取参与者 QoS");
  std::size_t size = 0; // 导航已配置身份时不可覆盖
  if (get_user_data_(qos.get(), nullptr, &size) && size > 0) {
    return node;
  }
  // 车端节点按参与者 user_data 匹配来源，前 16 字节为自身 GUID，后接控制器令牌。
  std::array<std::uint8_t, 16> guid {}; // 参与者 GUID
  wire::require(get_guid_(node, guid.data()) >= 0, "读取参与者 GUID");
  constexpr std::array<std::uint8_t, 12> kToken { 'P', 'R', 'O', 'X', 'Y', '_',
                                                  'T', 'O', 'K', 'E', 'N', 0 }; // 路由令牌
  std::array<std::uint8_t, 16 + kToken.size()> user_data {};                    // 车端匹配信息
  std::ranges::copy(guid, user_data.begin());
  std::ranges::copy(kToken, user_data.begin() + 16);
  user_data_(qos.get(), user_data.data(), std::uint32_t(user_data.size()));
  wire::require(set_qos_(node, qos.get()) >= 0, "设置参与者 QoS");
  return node;
}
#endif

} // namespace deepal::sr::dds
