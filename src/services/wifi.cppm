// Wi-Fi 服务：开关、权限、附近网络和连接进度，每项状态一个 Property。
// Android 主线程在系统回调里发布版本化二进制快照，这里解码后在同一次 UI 任务里逐项写入。

module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.services.wifi;

import std;
import yuri.core;
import yuri.ui;
import deepal.app.platform;

export namespace deepal {

using yuri::Signal;
using yuri::ui::Property;

/** 与 Kotlin WifiRules 的 security 数值一致。 */
enum class WifiSecurity : int { Open = 0, Wpa2 = 1, Wpa3 = 2, Unsupported = 3, Connected = 4 };

/** 附近网络列表项，只包含界面需要的扫描结果。 */
struct WifiNetwork {
  std::string ssid;                          // 网络名称
  int level = 0;                             // 信号格数 0–4
  WifiSecurity security = WifiSecurity::Open; // 加密类型
  bool connected = false;                    // 是否为当前连接
  bool operator==(const WifiNetwork &) const = default;
};

/** Wi-Fi 服务。所有属性在 UI 线程读写；命令只发出请求，结果由平台回调后写入属性。 */
class WifiService {
public:
  Property<bool> supported { false };  // 设备是否有 WifiManager
  Property<bool> enabled { false };    // Wi-Fi 开关状态
  Property<bool> permission { false }; // 附近设备与定位权限
  Property<bool> scanning { false };   // 正在等待系统扫描广播
  Property<bool> connected { false };  // 当前是否连接 Wi-Fi
  Property<bool> location { true };    // 系统定位是否开启，仅用于空列表说明
  Property<int> connect_state { 0 };   // 0 空闲，1 连接中，2 已连接，3 失败
  Property<int> connect_id { 0 };      // 最近一次请求编号，避免把旧回调当作新结果
  Property<std::string> connect_ssid;    // 最近一次连接请求的网络
  Property<std::string> connect_message; // 连接反馈，不把请求受理当成成功
  Property<std::string> current_ssid;    // 当前网络名称，不可读时为空
  Property<std::string> current_ip;      // 当前 IPv4 地址，未分配时为空
  Property<std::string> scan_message;    // 扫描、权限或开关诊断
  Property<std::vector<WifiNetwork>> networks; // 附近网络

  /** 平台送达了一轮快照；每轮都发射一次，与各项的值是否变化无关。UI 线程发射。 */
  Signal<> published;

  /**
   * 写入平台发布的一轮快照。
   * @param bytes 版本化二进制快照，协议与 Kotlin WifiService.encode 一致
   */
  void publish_snapshot(const std::vector<std::uint8_t> &bytes);

  /** 扫描附近网络并刷新当前连接信息。 */
  void refresh();

  /**
   * 用口令请求连接指定网络；结果由平台回调后写入属性。
   * @param request_id 本次请求编号，用于核对回调
   */
  void connect(std::string_view ssid, WifiSecurity security, std::string_view password, int request_id);

  /** 请求运行时的附近设备与定位权限。 */
  void request_permission();

  /** 设备允许时尝试开启 Wi-Fi。 */
  void enable();

  /** 创建服务；Windows 预览写入设计稿数值。 */
  WifiService();

private:
  /** 把一轮状态逐项写入属性；连接结果相关的字段先于 connect_state 写入。 */
  void apply(bool supported, bool enabled, bool permission, bool scanning, bool connected, bool location,
             int state, int id, std::string request_ssid, std::string message, std::string ssid,
             std::string ip, std::string scan, std::vector<WifiNetwork> found);

#ifdef _WIN32
  // Windows 预览沿用设计稿数值；这些初值不编入 Android。
  std::vector<WifiNetwork> demo_networks_ {
    {"DEEPAL-5G", 4, WifiSecurity::Wpa2, true},
    {"DEEPAL-Guest", 3, WifiSecurity::Open, false},
    {"HOME-2.4G", 3, WifiSecurity::Wpa2, false},
    {"Studio-5G", 2, WifiSecurity::Wpa3, false},
    {"WeakNet", 1, WifiSecurity::Wpa2, false},
  };
  std::string demo_ssid_ { "DEEPAL-5G" };
  std::string demo_message_; // 扫描诊断
  std::string demo_request_ssid_;
  std::string demo_request_message_;
  int demo_request_id_ = 0;
  int demo_state_ = 0;
  bool demo_enabled_ = true;
  bool demo_scanning_ = false;
#endif
};

WifiService &wifi();

} // namespace deepal

namespace deepal {

constexpr std::size_t kWifiSnapshotLimit = 256 * 1024; // 快照大小上限
constexpr std::uint32_t kWifiNetworkLimit = 256;       // 网络条数上限

/**
 * 从发布缓冲区读取 32 位整数。
 * @param bytes 协议缓冲区
 * @param offset 当前读取位置
 * @param ok 越界时置为 false
 * @return 大端整数
 */
std::uint32_t read_u32(const std::vector<std::uint8_t> &bytes, std::size_t &offset, bool &ok) {
  if (offset + 4 > bytes.size()) {
    ok = false;
    return 0;
  }
  const auto value = (static_cast<std::uint32_t>(bytes[offset]) << 24)
    | (static_cast<std::uint32_t>(bytes[offset + 1]) << 16)
    | (static_cast<std::uint32_t>(bytes[offset + 2]) << 8)
    | static_cast<std::uint32_t>(bytes[offset + 3]);
  offset += 4;
  return value;
}

/**
 * 读取长度前缀的 UTF-8 字符串。
 * @param bytes 协议缓冲区
 * @param offset 当前读取位置
 * @param ok 越界或超长时置为 false
 * @return 解码文本
 */
std::string read_text(const std::vector<std::uint8_t> &bytes, std::size_t &offset, bool &ok) {
  const auto length = read_u32(bytes, offset, ok);
  if (!ok || length > 4096 || offset + length > bytes.size()) {
    ok = false;
    return {};
  }
  std::string text(reinterpret_cast<const char *>(bytes.data() + offset), length);
  offset += length;
  return text;
}

/**
 * 校验演示口令是否符合 WPA 规则。
 * @param security 目标加密类型
 * @param password 界面输入
 * @return 错误提示，空值表示通过
 */
std::string demo_password_error(const WifiSecurity security, const std::string_view password) {
  if (security == WifiSecurity::Open) {
    return {};
  }
  if (security != WifiSecurity::Wpa2 && security != WifiSecurity::Wpa3) {
    return "暂不支持此加密方式";
  }
  const bool ascii = std::ranges::all_of(password, [](const unsigned char ch) {
    return ch >= 0x20 && ch <= 0x7e;
  });
  if (password.size() >= 8 && password.size() <= 63) {
    return ascii ? std::string() : "密码只能包含英文、数字和常用符号";
  }
  if (password.size() == 64) {
    const bool hex = std::ranges::all_of(password, [](const unsigned char ch) {
      return (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F');
    });
    return hex ? std::string() : "64 位密码只能包含十六进制字符";
  }
  return "密码长度应为 8–63 位";
}

void WifiService::apply(
  const bool is_supported, const bool is_enabled, const bool has_permission, const bool is_scanning,
  const bool is_connected, const bool has_location, const int state, const int id, std::string request_ssid,
  std::string message, std::string ssid, std::string ip, std::string scan, std::vector<WifiNetwork> found
) {
  supported = is_supported;
  enabled = is_enabled;
  permission = has_permission;
  scanning = is_scanning;
  connected = is_connected;
  location = has_location;
  // 连接结果的消费者在 connect_state 变化时读取其余字段，所以它最后写入。
  connect_id = id;
  connect_ssid = std::move(request_ssid);
  connect_message = std::move(message);
  connect_state = state;
  current_ssid = std::move(ssid);
  current_ip = std::move(ip);
  scan_message = std::move(scan);
  networks = std::move(found);
  published.emit();
}

void WifiService::publish_snapshot(const std::vector<std::uint8_t> &bytes) {
  std::size_t offset = 0;
  bool ok = true;
  if (read_u32(bytes, offset, ok) != 1 || !ok) {
    return;
  }
  read_u32(bytes, offset, ok); // revision，平台每次发布递增；逐项属性只按值判断是否变化
  const auto flags = read_u32(bytes, offset, ok);
  const auto state = read_u32(bytes, offset, ok);
  const auto id = read_u32(bytes, offset, ok);
  const auto count = read_u32(bytes, offset, ok);
  auto request_ssid = read_text(bytes, offset, ok);
  auto message = read_text(bytes, offset, ok);
  auto ssid = read_text(bytes, offset, ok);
  auto ip = read_text(bytes, offset, ok);
  auto scan = read_text(bytes, offset, ok);
  if (!ok || count > kWifiNetworkLimit) {
    return;
  }
  std::vector<WifiNetwork> found;
  found.reserve(count);
  for (std::uint32_t index = 0; index < count && ok; ++index) {
    WifiNetwork network;
    network.ssid = read_text(bytes, offset, ok);
    const auto level = read_u32(bytes, offset, ok);
    const auto security = read_u32(bytes, offset, ok);
    const auto linked = read_u32(bytes, offset, ok);
    if (!ok) {
      break;
    }
    network.level = static_cast<int>(std::min<std::uint32_t>(level, 4));
    network.security = security <= 4 ? static_cast<WifiSecurity>(security) : WifiSecurity::Unsupported;
    network.connected = linked != 0;
    found.push_back(std::move(network));
  }
  if (!ok) {
    return;
  }
  apply((flags & 1) != 0, (flags & 2) != 0, (flags & 4) != 0, (flags & 8) != 0, (flags & 16) != 0,
        (flags & 32) != 0, static_cast<int>(std::min<std::uint32_t>(state, 3)), static_cast<int>(id),
        std::move(request_ssid), std::move(message), std::move(ssid), std::move(ip), std::move(scan),
        std::move(found));
}

void WifiService::refresh() {
#ifdef __ANDROID__
  with_host([](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "wifiScan", "()Z");
    return id && env->CallBooleanMethod(activity, id);
  });
#elif defined(_WIN32)
  // 与真实平台一样异步送达：打开面板的调用方先完成激活，随后才收到这一轮快照。
  demo_scanning_ = false;
  demo_message_.clear();
  yuri::ui::dispatcher.post([this] {
    apply(true, demo_enabled_, true, demo_scanning_, !demo_ssid_.empty(), true, demo_state_, demo_request_id_,
          demo_request_ssid_, demo_request_message_, demo_ssid_, "192.168.1.42", demo_message_, demo_networks_);
  });
#endif
}

void WifiService::connect(
  const std::string_view ssid, const WifiSecurity security, const std::string_view password, const int request_id
) {
#ifdef __ANDROID__
  with_host([name = std::string(ssid), security, secret = std::string(password), request_id](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "wifiConnect", "([BI[BI)Z");
    if (!id) {
      return false;
    }
    const auto array_of = [&](const std::string_view text) {
      const auto array = env->NewByteArray(static_cast<jsize>(text.size()));
      if (array != nullptr && !text.empty()) {
        env->SetByteArrayRegion(
          array, 0, static_cast<jsize>(text.size()), reinterpret_cast<const jbyte *>(text.data())
        );
      }
      return array;
    };
    const auto name_array = array_of(name);
    const auto secret_array = array_of(secret);
    const jvalue args[] {
      {.l = name_array},
      {.i = static_cast<jint>(security)},
      {.l = secret_array},
      {.i = static_cast<jint>(request_id)},
    };
    return env->CallBooleanMethodA(activity, id, args) == JNI_TRUE;
  });
#elif defined(_WIN32)
  // 预览按 WPA 规则校验口令后直接给出结果。
  demo_request_ssid_ = ssid;
  demo_request_id_ = request_id;
  const auto error = demo_password_error(security, password);
  if (!error.empty()) {
    demo_state_ = 3;
    demo_request_message_ = error;
  } else {
    bool changed = false;
    for (const auto &network : demo_networks_) {
      if (network.ssid == ssid && network.security != security) {
        changed = true;
      }
    }
    if (changed) {
      demo_state_ = 3;
      demo_request_message_ = "网络加密方式已变化，请刷新列表";
    } else {
      demo_state_ = 2;
      demo_request_message_ = "已连接 " + std::string(ssid);
      demo_ssid_ = ssid;
      demo_message_.clear();
      for (auto &network : demo_networks_) {
        network.connected = network.ssid == ssid;
      }
    }
  }
  apply(true, demo_enabled_, true, demo_scanning_, !demo_ssid_.empty(), true, demo_state_, demo_request_id_,
        demo_request_ssid_, demo_request_message_, demo_ssid_, "192.168.1.42", demo_message_, demo_networks_);
#endif
}

void WifiService::request_permission() {
#ifdef __ANDROID__
  with_host([](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "wifiRequestPermissions", "()Z");
    return id && env->CallBooleanMethod(activity, id);
  });
#endif
}

void WifiService::enable() {
#ifdef __ANDROID__
  with_host([](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "wifiEnable", "()Z");
    return id && env->CallBooleanMethod(activity, id);
  });
#elif defined(_WIN32)
  if (!demo_enabled_) {
    demo_enabled_ = true;
    demo_message_.clear();
  }
  apply(true, demo_enabled_, true, demo_scanning_, !demo_ssid_.empty(), true, demo_state_, demo_request_id_,
        demo_request_ssid_, demo_request_message_, demo_ssid_, "192.168.1.42", demo_message_, demo_networks_);
#endif
}

WifiService::WifiService() {
#ifdef _WIN32
  // Windows 预览沿用设计稿数值；这些初值不编入 Android。
  apply(true, demo_enabled_, true, demo_scanning_, !demo_ssid_.empty(), true, demo_state_, demo_request_id_,
        demo_request_ssid_, demo_request_message_, demo_ssid_, "192.168.1.42", demo_message_, demo_networks_);
#endif
}

WifiService &wifi() {
  return *yuri::injector->get_required_service<WifiService>();
}

} // namespace deepal
