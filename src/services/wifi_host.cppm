module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.wifi_host;

import std;
import deepal.android_host;

export namespace deepal {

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

/** Kotlin 主线程发布的 Wi-Fi 快照，C++ 界面线程只读取副本。 */
struct WifiSnapshot {
  unsigned revision = 0;       // 每次发布递增，用来丢弃重复刷新
  bool supported = false;      // 设备是否有 WifiManager
  bool enabled = false;        // Wi-Fi 开关状态
  bool permission = false;     // 附近设备与定位权限
  bool scanning = false;       // 正在等待系统扫描广播
  bool connected = false;      // 当前是否连接 Wi-Fi
  bool location = true;        // 系统定位是否开启，仅用于空列表说明
  int connect_state = 0;       // 0 空闲，1 连接中，2 已连接，3 失败
  int connect_id = 0;          // 最近一次请求编号，避免把旧回调当作新结果
  std::string connect_ssid;    // 最近一次连接请求的网络
  std::string connect_message; // 连接反馈，不把请求受理当成成功
  std::string current_ssid;    // 当前网络名称，不可读时为空
  std::string current_ip;      // 当前 IPv4 地址，未分配时为空
  std::string scan_message;    // 扫描、权限或开关诊断
  std::vector<WifiNetwork> networks; // 附近网络
  bool operator==(const WifiSnapshot &) const = default;
};

/** 读取最近一次快照。Android 返回平台发布值；Windows 仅用于设计预览。 */
WifiSnapshot wifi_snapshot();

/** 扫描附近网络并刷新当前连接信息。 */
void wifi_refresh();

/**
 * 用口令请求连接指定网络；结果由平台回调后写入快照。
 * @param request_id 本次请求编号，用于核对回调
 */
void wifi_connect(std::string_view ssid, WifiSecurity security, std::string_view password, int request_id);

/** 请求运行时的附近设备与定位权限。 */
void wifi_request_permission();

/** 设备允许时尝试开启 Wi-Fi。 */
void wifi_enable();

} // namespace deepal

namespace deepal {

#ifdef __ANDROID__

std::mutex wifi_mutex;        // 保护 Kotlin 写入与界面线程读取
WifiSnapshot wifi_cache;      // 最近一次平台快照

constexpr std::size_t kWifiSnapshotLimit = 256 * 1024; // 快照大小上限
constexpr std::uint32_t kWifiNetworkLimit = 256;       // 网络条数上限

/**
 * 从发布缓冲区读取 32 位整数。
 * @param bytes 协议缓冲区
 * @param offset 当前读取位置
 * @param ok 越界时置为 false
 * @return 大端整数
 */
std::uint32_t read_wifi_u32(const std::vector<std::uint8_t> &bytes, std::size_t &offset, bool &ok) {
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
std::string read_wifi_text(const std::vector<std::uint8_t> &bytes, std::size_t &offset, bool &ok) {
  const auto length = read_wifi_u32(bytes, offset, ok);
  if (!ok || length > 4096 || offset + length > bytes.size()) {
    ok = false;
    return {};
  }
  std::string text(reinterpret_cast<const char *>(bytes.data() + offset), length);
  offset += length;
  return text;
}

/**
 * 解析 Kotlin 按版本发布的快照字段。
 * @param bytes 编码后的快照
 * @return 协议有效时返回完整快照
 */
std::optional<WifiSnapshot> decode_wifi_snapshot(const std::vector<std::uint8_t> &bytes) {
  std::size_t offset = 0;
  bool ok = true;
  if (read_wifi_u32(bytes, offset, ok) != 1 || !ok) return std::nullopt;
  WifiSnapshot snapshot;
  snapshot.revision = read_wifi_u32(bytes, offset, ok);
  const auto flags = read_wifi_u32(bytes, offset, ok);
  snapshot.supported = (flags & 1) != 0;
  snapshot.enabled = (flags & 2) != 0;
  snapshot.permission = (flags & 4) != 0;
  snapshot.scanning = (flags & 8) != 0;
  snapshot.connected = (flags & 16) != 0;
  snapshot.location = (flags & 32) != 0;
  const auto state = read_wifi_u32(bytes, offset, ok);
  snapshot.connect_state = state <= 3 ? static_cast<int>(state) : 3;
  snapshot.connect_id = static_cast<int>(read_wifi_u32(bytes, offset, ok));
  const auto count = read_wifi_u32(bytes, offset, ok);
  if (!ok || count > kWifiNetworkLimit) return std::nullopt;
  snapshot.connect_ssid = read_wifi_text(bytes, offset, ok);
  snapshot.connect_message = read_wifi_text(bytes, offset, ok);
  snapshot.current_ssid = read_wifi_text(bytes, offset, ok);
  snapshot.current_ip = read_wifi_text(bytes, offset, ok);
  snapshot.scan_message = read_wifi_text(bytes, offset, ok);
  if (!ok) return std::nullopt;
  snapshot.networks.reserve(count);
  for (std::uint32_t index = 0; index < count; ++index) {
    WifiNetwork network;
    network.ssid = read_wifi_text(bytes, offset, ok);
    const auto level = read_wifi_u32(bytes, offset, ok);
    const auto security = read_wifi_u32(bytes, offset, ok);
    const auto connected = read_wifi_u32(bytes, offset, ok);
    if (!ok) return std::nullopt;
    network.level = static_cast<int>(std::min<std::uint32_t>(level, 4));
    network.security = security <= 4 ? static_cast<WifiSecurity>(security) : WifiSecurity::Unsupported;
    network.connected = connected != 0;
    snapshot.networks.push_back(std::move(network));
  }
  if (!ok) return std::nullopt;
  return snapshot;
}

/**
 * 接收 Kotlin 主线程发布的 Wi-Fi 快照。
 * @param bytes 版本化二进制快照
 */
extern "C" JNIEXPORT void JNICALL Java_dev_deepal_desktop_WifiController_publish(
  JNIEnv *env, jobject, jbyteArray data
) {
  if (data == nullptr) return;
  const auto length = static_cast<std::size_t>(env->GetArrayLength(data));
  if (length > kWifiSnapshotLimit) return;
  std::vector<std::uint8_t> bytes(length);
  if (length > 0) env->GetByteArrayRegion(data, 0, static_cast<jsize>(length), reinterpret_cast<jbyte *>(bytes.data()));
  const auto parsed = decode_wifi_snapshot(bytes);
  if (!parsed) return;
  const std::lock_guard lock {wifi_mutex};
  wifi_cache = *parsed;
}

#elif defined(_WIN32)

WifiSnapshot demo_wifi {
  .revision = 1,
  .supported = true,
  .enabled = true,
  .permission = true,
  .scanning = false,
  .connected = true,
  .location = true,
  .connect_state = 0,
  .current_ssid = "DEEPAL-5G",
  .current_ip = "192.168.1.42",
  .networks = {
    {"DEEPAL-5G", 4, WifiSecurity::Wpa2, true},
    {"DEEPAL-Guest", 3, WifiSecurity::Open, false},
    {"HOME-2.4G", 3, WifiSecurity::Wpa2, false},
    {"Studio-5G", 2, WifiSecurity::Wpa3, false},
    {"WeakNet", 1, WifiSecurity::Wpa2, false},
  },
}; // Windows 设计预览数据，不编入 Android

/**
 * 校验演示口令是否符合 WPA 规则。
 * @param security 目标加密类型
 * @param password 界面输入
 * @return 错误提示，空值表示通过
 */
std::string demo_password_error(const WifiSecurity security, const std::string_view password) {
  if (security == WifiSecurity::Open) return {};
  if (security != WifiSecurity::Wpa2 && security != WifiSecurity::Wpa3) return "暂不支持此加密方式";
  const bool ascii = std::ranges::all_of(password, [](const unsigned char ch) { return ch >= 0x20 && ch <= 0x7e; });
  if (password.size() >= 8 && password.size() <= 63) return ascii ? std::string() : "密码只能包含英文、数字和常用符号";
  if (password.size() == 64) {
    const bool hex = std::ranges::all_of(password, [](const unsigned char ch) {
      return (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F');
    });
    return hex ? std::string() : "64 位密码只能包含十六进制字符";
  }
  return "密码长度应为 8–63 位";
}

#endif

WifiSnapshot wifi_snapshot() {
#ifdef __ANDROID__
  const std::lock_guard lock {wifi_mutex};
  return wifi_cache;
#elif defined(_WIN32)
  return demo_wifi;
#else
  return {};
#endif
}

void wifi_refresh() {
#ifdef __ANDROID__
  with_host([](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "wifiScan", "()Z");
    return id && env->CallBooleanMethod(activity, id);
  });
#elif defined(_WIN32)
  demo_wifi.scanning = false;
  demo_wifi.scan_message.clear();
  ++demo_wifi.revision;
#endif
}

void wifi_connect(
  const std::string_view ssid, const WifiSecurity security, const std::string_view password, const int request_id
) {
#ifdef __ANDROID__
  with_host([name = std::string(ssid), security, secret = std::string(password), request_id](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "wifiConnect", "([BI[BI)Z");
    if (!id) return false;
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
  ++demo_wifi.revision;
  demo_wifi.connect_ssid = std::string(ssid);
  demo_wifi.connect_id = request_id;
  const auto error = demo_password_error(security, password);
  if (!error.empty()) {
    demo_wifi.connect_state = 3;
    demo_wifi.connect_message = error;
    return;
  }
  for (const auto &network : demo_wifi.networks) {
    if (network.ssid == ssid && network.security != security) {
      demo_wifi.connect_state = 3;
      demo_wifi.connect_message = "网络加密方式已变化，请刷新列表";
      return;
    }
  }
  demo_wifi.connect_state = 2;
  demo_wifi.connect_message = "已连接 " + std::string(ssid);
  demo_wifi.connected = true;
  demo_wifi.current_ssid = std::string(ssid);
  demo_wifi.current_ip = "192.168.1.42";
  demo_wifi.scan_message.clear();
  for (auto &network : demo_wifi.networks) network.connected = network.ssid == ssid;
#else
  static_cast<void>(ssid);
  static_cast<void>(security);
  static_cast<void>(password);
  static_cast<void>(request_id);
#endif
}

void wifi_request_permission() {
#ifdef __ANDROID__
  with_host([](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "wifiRequestPermissions", "()Z");
    return id && env->CallBooleanMethod(activity, id);
  });
#endif
}

void wifi_enable() {
#ifdef __ANDROID__
  with_host([](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "wifiEnable", "()Z");
    return id && env->CallBooleanMethod(activity, id);
  });
#elif defined(_WIN32)
  if (!demo_wifi.enabled) {
    demo_wifi.enabled = true;
    demo_wifi.scan_message.clear();
    ++demo_wifi.revision;
  }
#endif
}

} // namespace deepal
