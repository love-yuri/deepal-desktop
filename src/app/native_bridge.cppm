// Kotlin 向 native 上报状态的唯一入口。
// 六个 publish* 按 (channel, key) 分发到对应服务的属性；卡片帧通知带 Java 对象，单独走 postFrame。
// 所有上报都先切到 UI 线程；通道与键的数值必须与 Kotlin 的 Channels.kt 一致。

//
// 仅 Android 编译：JNI 入口在车机上才有意义，其他平台这是一个空模块。
//

module;
#ifdef __ANDROID__
#include <jni.h>
#include <android/surface_texture.h>
#include <android/surface_texture_jni.h>
#endif

export module deepal.app.native_bridge;

#ifdef __ANDROID__
import std;
import yuri.core;
import yuri.graphics.types;
import yuri.ui;
import yuri.utils;
import deepal.app.shell_state;
import deepal.services.appearance;
import deepal.services.apps;
import deepal.services.connectivity;
import deepal.services.display_card;
import deepal.services.map_host;
import deepal.services.media;
import deepal.services.settings;
import deepal.services.wifi;
import deepal.vehicle_control.drive_assist;
import deepal.vehicle_control.hvac;
import deepal.vehicle_control.vehicle_state;

namespace deepal::bridge {

using yuri::graphics::Image;
using yuri::graphics::ImagePtr;

enum class Channel : int {
  Appearance = 1, Vehicle = 2, DriveAssist = 3, Hvac = 4,
  Media = 5, Wifi = 6, Connectivity = 7, Card = 8, Shell = 9, Settings = 10,
};
enum class AppearanceKey : int { Flags = 1 };
enum class VehicleKey : int {
  Speed = 1,
  Gear = 2,
  CurrentGear = 3,
  RangeKm = 4,
  Battery = 5,
  ChargeKm = 6,
  ChargeConsumption = 7,
  Lamps = 8,
  Outside = 9,
  TurnLeft = 10,
  TurnRight = 11,
  Brake = 12,
  BeltWarnings = 13,
  Charging = 14,
  Discharging = 15,
  HighBeam = 16,
  AutoHold = 17,
};
enum class DriveAssistKey : int {
  AccWorkMode = 1,
  IaccWorkMode = 2,
  AccIacchwaMode = 3,
  AdsStatusInfo = 4,
  DriveAssistFeedback = 5,
  CruiseIndicate = 6,
  TargetCruiseSpeed = 7,
  AdsAutoDriveState = 8,
  AdsNdaStatus = 9,
  SmartMode = 10,
  SmartTone = 11,
  SpeedLimitKph = 12,
  CruiseKph = 13,
};
enum class HvacKey : int { Round = 1, Diagnostic = 2, ErrorTarget = 16, ErrorMessage = 17 };
enum class MediaKey : int { Session = 1, Artwork = 2 };
enum class WifiKey : int { Snapshot = 1 };
enum class ConnectivityKey : int { State = 1 };
enum class CardKey : int {
  MapEmbedded = 1,
  AppState = 2,
  MapHome = 3,
  MapPhoneLoggedIn = 4,
  MapPoint = 5,
  MapPointDetail = 6,
  MapAppearance = 7
};
enum class ShellKey : int { Back = 1 };
enum class SettingsKey : int { State = 1, Message = 2, DefaultDesktop = 3 };

constexpr std::size_t kIntArrayLimit = 64;   // Ints 消息的最大元素数
constexpr std::size_t kBlobLimit = 4 * 1024 * 1024; // Blob 消息的最大字节数
constexpr std::int32_t kOutsideUnknown = std::numeric_limits<std::int32_t>::min(); // 车外温度未知

std::optional<std::pair<int, int>> hvac_error_; // 已收到目标值、还在等待说明文字的空调失败

/**
 * 把一次上报切到 UI 线程执行。
 * @tparam F 上报的处理函数
 * @param fn 处理函数，在 UI 线程执行
 */
template <typename F>
void deliver(F &&fn) {
  yuri::ui::dispatcher.post([fn = std::forward<F>(fn)]() mutable {
    fn();
  });
}

/**
 * 把 Java 字符串转成标准 UTF-8。
 * @param env JNI 环境
 * @param text Java 字符串，可为空
 */
std::string utf8(JNIEnv *env, jstring text) {
  if (!text) {
    return {};
  }
  const jsize length = env->GetStringLength(text);
  const auto *const chars = env->GetStringChars(text, nullptr);
  if (!chars) {
    return {};
  }
  // JNI 的 GetStringUTFChars 对增补字符给出 CESU-8，歌名里的表情会坏掉，这里按 UTF-16 自己转。
  std::string out;
  out.reserve(static_cast<std::size_t>(length) * 3u);
  for (jsize i = 0; i < length; ++i) {
    std::uint32_t point = chars[i];
    if (point >= 0xD800 && point <= 0xDBFF && i + 1 < length && chars[i + 1] >= 0xDC00 && chars[i + 1] <= 0xDFFF) {
      point = 0x10000 + ((point - 0xD800) << 10) + (chars[i + 1] - 0xDC00);
      ++i;
    }
    if (point < 0x80) {
      out.push_back(static_cast<char>(point));
    } else if (point < 0x800) {
      out.push_back(static_cast<char>(0xC0 | (point >> 6)));
      out.push_back(static_cast<char>(0x80 | (point & 0x3F)));
    } else if (point < 0x10000) {
      out.push_back(static_cast<char>(0xE0 | (point >> 12)));
      out.push_back(static_cast<char>(0x80 | ((point >> 6) & 0x3F)));
      out.push_back(static_cast<char>(0x80 | (point & 0x3F)));
    } else {
      out.push_back(static_cast<char>(0xF0 | (point >> 18)));
      out.push_back(static_cast<char>(0x80 | ((point >> 12) & 0x3F)));
      out.push_back(static_cast<char>(0x80 | ((point >> 6) & 0x3F)));
      out.push_back(static_cast<char>(0x80 | (point & 0x3F)));
    }
  }
  env->ReleaseStringChars(text, chars);
  return out;
}

/** 大端字节流的读取游标，对应 Kotlin 的 DataOutputStream。 */
struct Reader {
  const std::vector<std::uint8_t> &bytes; // 待读字节
  std::size_t offset = 0;                 // 当前读取位置
  bool ok = true;                         // 越界后置为 false

  /** 读取 8 位整数。 */
  std::uint8_t u8() {
    if (offset >= bytes.size()) {
      ok = false;
      return 0;
    }
    return bytes[offset++];
  }

  /** 读取大端 32 位整数。 */
  std::int32_t i32() {
    if (offset + 4 > bytes.size()) {
      ok = false;
      return 0;
    }
    const auto value = (static_cast<std::uint32_t>(bytes[offset]) << 24)
      | (static_cast<std::uint32_t>(bytes[offset + 1]) << 16)
      | (static_cast<std::uint32_t>(bytes[offset + 2]) << 8) | static_cast<std::uint32_t>(bytes[offset + 3]);
    offset += 4;
    return static_cast<std::int32_t>(value);
  }

  /** 读取大端 64 位整数。 */
  std::int64_t i64() {
    const auto high = static_cast<std::uint32_t>(i32());
    const auto low = static_cast<std::uint32_t>(i32());
    return static_cast<std::int64_t>((static_cast<std::uint64_t>(high) << 32) | low);
  }

  /** 读取大端 IEEE 754 单精度浮点数。 */
  float f32() {
    const auto bits = static_cast<std::uint32_t>(i32());
    float value = 0.f;
    std::memcpy(&value, &bits, sizeof(value));
    return value;
  }

  /** 读取长度前缀的 UTF-8 字符串。 */
  std::string text() {
    const auto length = i32();
    if (!ok || length < 0 || static_cast<std::size_t>(length) > bytes.size() - offset) {
      ok = false;
      return {};
    }
    std::string value(reinterpret_cast<const char *>(bytes.data() + offset), static_cast<std::size_t>(length));
    offset += static_cast<std::size_t>(length);
    return value;
  }
};

/** 按 (channel, key) 把一个整数写到服务的属性。 */
void publish_int(const int channel, const int key, const int value) {
  switch (static_cast<Channel>(channel)) {
    case Channel::Appearance:
      if (static_cast<AppearanceKey>(key) == AppearanceKey::Flags) {
        appearance().apply(value);
      }
      break;
    case Channel::Vehicle:
      switch (static_cast<VehicleKey>(key)) {
        case VehicleKey::Speed:
          vehicle().speed_kph = value;
          break;
        case VehicleKey::Gear:
          vehicle().gear = gear_from_code(value);
          break;
        case VehicleKey::CurrentGear:
          vehicle().current_gear = value;
          break;
        case VehicleKey::RangeKm:
          vehicle().range_km = value;
          break;
        case VehicleKey::Battery:
          vehicle().battery = value;
          break;
        case VehicleKey::Lamps:
          vehicle().lamps = value;
          break;
        case VehicleKey::HighBeam: vehicle().high_beam = value; break;
        case VehicleKey::AutoHold: vehicle().auto_hold = value; break;
        case VehicleKey::Brake:
          vehicle().brake = value;
          break;
        case VehicleKey::TurnLeft: vehicle().turn_left = value; break;
        case VehicleKey::TurnRight: vehicle().turn_right = value; break;
        case VehicleKey::BeltWarnings: vehicle().belt_warnings = value; break;
        case VehicleKey::Charging: vehicle().set_power_light(PowerFlow::Charging, value); break;
        case VehicleKey::Discharging:
          vehicle().set_power_light(PowerFlow::Discharging, value);
          break;
        case VehicleKey::Outside:
          vehicle().outside =
            value == kOutsideUnknown ? std::optional<int> {} : std::optional<int> { value };
          break;
        default:
          break;
      }
      break;
    case Channel::DriveAssist:
      switch (static_cast<DriveAssistKey>(key)) {
        case DriveAssistKey::AccWorkMode:
          drive_assist().acc_work_mode = value;
          break;
        case DriveAssistKey::IaccWorkMode:
          drive_assist().iacc_work_mode = value;
          break;
        case DriveAssistKey::AccIacchwaMode:
          drive_assist().acc_iacchwa_mode = value;
          break;
        case DriveAssistKey::AdsStatusInfo:
          drive_assist().ads_status_info = value;
          break;
        case DriveAssistKey::DriveAssistFeedback:
          drive_assist().drive_assist_feedback = value;
          break;
        case DriveAssistKey::CruiseIndicate:
          drive_assist().cruise_indicate = value;
          break;
        case DriveAssistKey::TargetCruiseSpeed:
          drive_assist().target_cruise_speed = value;
          break;
        case DriveAssistKey::AdsAutoDriveState:
          drive_assist().ads_auto_drive_state = value;
          break;
        case DriveAssistKey::AdsNdaStatus:
          drive_assist().ads_nda_status = value;
          break;
        case DriveAssistKey::SmartMode:
          drive_assist().smart_mode = value;
          break;
        case DriveAssistKey::SmartTone:
          drive_assist().smart_tone = value;
          break;
        case DriveAssistKey::SpeedLimitKph: drive_assist().speed_limit_kph = value; break;
        case DriveAssistKey::CruiseKph: drive_assist().cruise_kph = value; break;
      }
      break;
    case Channel::Card:
      switch (static_cast<CardKey>(key)) {
        case CardKey::MapEmbedded: map().publish_embedded(value != 0); break;
        case CardKey::AppState: apps().publish_state(value); break;
        case CardKey::MapHome: map().home_visible = value != 0; break;
        case CardKey::MapPhoneLoggedIn: map().phone_logged_in = value != 0; break;
        case CardKey::MapAppearance: map().appearance = static_cast<MapSetting>(value); break;
        case CardKey::MapPoint:
        case CardKey::MapPointDetail: break; // 地点信息通过 publish_blob 整组提交
      }
      break;
    case Channel::Hvac:
      // 失败分两条上报：先目标值（key = ErrorTarget + 项序号），后说明文字。
      if (key >= static_cast<int>(HvacKey::ErrorTarget)) {
        hvac_error_ = std::pair(key - static_cast<int>(HvacKey::ErrorTarget), value);
      }
      break;
    case Channel::Shell:
      if (static_cast<ShellKey>(key) == ShellKey::Back) {
        shell().request(ShellAction::Dismiss);
      }
      break;
    case Channel::Settings:
      if (static_cast<SettingsKey>(key) == SettingsKey::State) {
        settings().publish(value);
      }
      break;
    default:
      break;
  }
}

/** 按 (channel, key) 写入一个单精度浮点数。 */
void publish_float(const int channel, const int key, const float value) {
  if (static_cast<Channel>(channel) != Channel::Vehicle) {
    return;
  }
  switch (static_cast<VehicleKey>(key)) {
    case VehicleKey::ChargeKm:
      vehicle().charge_km = value;
      break;
    case VehicleKey::ChargeConsumption:
      vehicle().charge_consumption = value;
      break;
    default:
      break;
  }
}

/** 按 (channel, key) 写入一组整数：一轮读回或一组相关的简单值。 */
void publish_ints(const int channel, const int key, const std::vector<std::int32_t> &values) {
  if (static_cast<Channel>(channel) == Channel::Hvac && static_cast<HvacKey>(key) == HvacKey::Round) {
    // 前 8 个是读数，第 9 个是可调位图，后 8 个是各项步长。
    if (values.size() < 17) {
      return;
    }
    std::array<int, 8> readback {};
    std::array<int, 8> steps {};
    for (std::size_t index = 0; index < 8; ++index) {
      readback[index] = values[index];
      steps[index] = values[9 + index];
    }
    hvac().publish_round(readback, static_cast<unsigned>(values[8]), steps);
  } else if (
    static_cast<Channel>(channel) == Channel::Connectivity && static_cast<ConnectivityKey>(key) == ConnectivityKey::State
  ) {
    if (values.size() < 5) {
      return;
    }
    connectivity().publish(values[0] != 0, values[1] != 0, values[2], values[3], values[4]);
  }
}

/** 按 (channel, key) 写入一段文字。 */
void publish_text(const int channel, const int key, std::string text) {
  if (static_cast<Channel>(channel) == Channel::Settings) {
    if (static_cast<SettingsKey>(key) == SettingsKey::Message) {
      settings().messages.emit(text);
    } else if (static_cast<SettingsKey>(key) == SettingsKey::DefaultDesktop) {
      settings().publish_desktop(std::move(text));
    }
    return;
  }
  if (static_cast<Channel>(channel) != Channel::Hvac) {
    return;
  }
  if (static_cast<HvacKey>(key) == HvacKey::Diagnostic) {
    hvac().publish_diagnostic(std::move(text));
  } else if (static_cast<HvacKey>(key) == HvacKey::ErrorMessage && hvac_error_) {
    constexpr std::array<std::string_view, 8> kKeys {
      "driver", "passenger", "fan", "front", "rear", "ac", "power", "recirc"
    };
    const auto [index, target] = *hvac_error_;
    hvac_error_.reset();
    if (index >= 0 && index < static_cast<int>(kKeys.size())) {
      hvac().report_error(kKeys[static_cast<std::size_t>(index)], target, std::move(text));
    }
  }
}

/** 解码媒体会话快照，协议与 Kotlin MediaService 的 encodeSession 一致。 */
void publish_media_session(const std::vector<std::uint8_t> &bytes) {
  Reader reader { bytes };
  if (reader.i32() != 1) {
    return;
  }
  MediaSession session;
  session.permission = reader.i32();
  session.available = reader.i32() != 0;
  session.playing = reader.i32() != 0;
  session.duration_ms = reader.i64();
  session.position_ms = reader.i64();
  session.speed = reader.f32();
  session.actions = static_cast<std::uint64_t>(reader.i64());
  session.rating_heart = reader.i32();
  session.title = reader.text();
  session.artist = reader.text();
  session.album = reader.text();
  session.app_name = reader.text();
  session.package_name = reader.text();
  session.artwork_key = reader.text();
  if (!reader.ok) {
    return;
  }
  media().publish_session(session);
}

/**
 * 解码封面数据：长度前缀的封面键，后面是编码后的图片。
 * @param bytes 封面消息
 */
void publish_media_artwork(const std::vector<std::uint8_t> &bytes) {
  Reader reader { bytes };
  const auto key = reader.text();
  if (!reader.ok || key.empty() || reader.offset > bytes.size()) {
    return;
  }
  const std::string encoded(reinterpret_cast<const char *>(bytes.data() + reader.offset), bytes.size() - reader.offset);
  // 解码放到线程池，封面最大几百 KB，不能占住 UI 线程。
  yuri::thread_manager->post([key, encoded] {
    ImagePtr image;
    if (!encoded.empty()) {
      image = Image::from_encoded(encoded);
    }
    deliver([key, image = std::move(image)] {
      media().publish_artwork(key, image);
    });
  });
}

/**
 * 地点查询可能晚于关闭操作返回，仅允许当前选点更新已经打开的详情。
 * @param key 首次选点或同一地点的补充信息
 * @param bytes Kotlin 端打包的地点数据
 */
void publish_map_point(const CardKey key, const std::vector<std::uint8_t> &bytes) {
  Reader reader { bytes };
  const int request = reader.i32();
  const bool routable = reader.u8() != 0;
  auto name = reader.text();
  auto address = reader.text();
  auto hours = reader.text();
  auto category = reader.text();
  auto distance = reader.text();
  if (!reader.ok || reader.offset != bytes.size() || !map().home_visible.get()) {
    return;
  }
  auto &state = shell();
  if (key == CardKey::MapPoint) {
    if (state.modal.get() || state.settings.get()) {
      return;
    }
    map().point_request = request;
  } else if (
    map().point_request != request || !state.modal.get() || state.sheet.get() != Sheet::MapPoint
  ) {
    return;
  }
  map().point_name = std::move(name);
  map().point_address = std::move(address);
  map().point_hours = std::move(hours);
  map().point_category = std::move(category);
  map().point_distance = std::move(distance);
  map().point_routable = routable;
  if (key == CardKey::MapPoint) {
    state.open(Sheet::MapPoint);
  }
}

/** 按 (channel, key) 写入一条二进制消息：需要保持一致的一组值。 */
void publish_blob(const int channel, const int key, const std::vector<std::uint8_t> &bytes) {
  if (static_cast<Channel>(channel) == Channel::Media) {
    if (static_cast<MediaKey>(key) == MediaKey::Session) {
      publish_media_session(bytes);
    } else {
      publish_media_artwork(bytes);
    }
  } else if (static_cast<Channel>(channel) == Channel::Wifi) {
    wifi().publish_snapshot(bytes);
  } else if (static_cast<Channel>(channel) == Channel::Card) {
    const auto card_key = static_cast<CardKey>(key);
    if (card_key == CardKey::MapPoint || card_key == CardKey::MapPointDetail) {
      publish_map_point(card_key, bytes);
    }
  }
}

/**
 * 复制一份 Java 整数数组。
 * @param env JNI 环境
 * @param array Java 数组，可为空
 */
std::vector<std::int32_t> copy_ints(JNIEnv *env, jintArray array) {
  std::vector<std::int32_t> values;
  if (!array) {
    return values;
  }
  const auto length = env->GetArrayLength(array);
  if (length <= 0 || static_cast<std::size_t>(length) > kIntArrayLimit) {
    return values;
  }
  values.resize(static_cast<std::size_t>(length));
  env->GetIntArrayRegion(array, 0, length, values.data());
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    return {};
  }
  return values;
}

/**
 * 复制一份 Java 字节数组。
 * @param env JNI 环境
 * @param array Java 数组，可为空
 */
std::vector<std::uint8_t> copy_bytes(JNIEnv *env, jbyteArray array) {
  std::vector<std::uint8_t> bytes;
  if (!array) {
    return bytes;
  }
  const auto length = env->GetArrayLength(array);
  if (length <= 0 || static_cast<std::size_t>(length) > kBlobLimit) {
    return bytes;
  }
  bytes.resize(static_cast<std::size_t>(length));
  env->GetByteArrayRegion(array, 0, length, reinterpret_cast<jbyte *>(bytes.data()));
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    return {};
  }
  return bytes;
}

} // namespace deepal::bridge

extern "C" {

JNIEXPORT void JNICALL
Java_dev_deepal_desktop_Native_publishInt(JNIEnv *, jobject, const jint channel, const jint key, const jint value) {
  deepal::bridge::deliver([=] {
    deepal::bridge::publish_int(channel, key, value);
  });
}

JNIEXPORT void JNICALL
Java_dev_deepal_desktop_Native_publishFloat(JNIEnv *, jobject, const jint channel, const jint key, const jfloat value) {
  deepal::bridge::deliver([=] {
    deepal::bridge::publish_float(channel, key, value);
  });
}

JNIEXPORT void JNICALL
Java_dev_deepal_desktop_Native_publishInts(JNIEnv *env, jobject, const jint channel, const jint key, jintArray values) {
  deepal::bridge::deliver([=, values = deepal::bridge::copy_ints(env, values)] {
    deepal::bridge::publish_ints(channel, key, values);
  });
}

JNIEXPORT void JNICALL
Java_dev_deepal_desktop_Native_publishText(JNIEnv *env, jobject, const jint channel, const jint key, jstring value) {
  deepal::bridge::deliver([=, text = deepal::bridge::utf8(env, value)] {
    deepal::bridge::publish_text(channel, key, std::move(text));
  });
}

JNIEXPORT void JNICALL
Java_dev_deepal_desktop_Native_publishBlob(JNIEnv *env, jobject, const jint channel, const jint key, jbyteArray value) {
  deepal::bridge::deliver([=, bytes = deepal::bridge::copy_bytes(env, value)] {
    deepal::bridge::publish_blob(channel, key, bytes);
  });
}

/** Java 主线程只投递消息，所有 GL 操作均在绘制批次中执行。 */
JNIEXPORT void JNICALL Java_dev_deepal_desktop_Native_postFrame(
  JNIEnv *env,
  jobject,
  const jint slot,
  const jlong token,
  jobject texture,
  const jint event
) {
  std::shared_ptr<ASurfaceTexture> surface;
  if (texture) {
    surface.reset(ASurfaceTexture_fromSurfaceTexture(env, texture), ASurfaceTexture_release);
  }
  yuri::ui::dispatcher.post([slot, token, surface = std::move(surface), event] {
    deepal::DisplayCard::notify(slot, token, surface, event);
  });
}

/** 虚拟屏输出尺寸可能大于卡片；原生按可见区域裁剪绘制并映射触摸。 */
JNIEXPORT void JNICALL Java_dev_deepal_desktop_Native_cardViewport(
  JNIEnv *,
  jobject,
  const jint slot,
  const jint display_width,
  const jint display_height,
  const jint visible_width,
  const jint visible_height
) {
  yuri::ui::dispatcher.post([=] {
    deepal::DisplayCard::viewport(slot, display_width, display_height, visible_width, visible_height);
  });
}

/** 托管窗口实际生效的矩形，擦除范围据此收进窗口真正覆盖的区域。 */
JNIEXPORT void JNICALL Java_dev_deepal_desktop_Native_hostedBounds(
  JNIEnv *,
  jobject,
  const jint slot,
  const jlong token,
  const jint left,
  const jint top,
  const jint width,
  const jint height,
  const jboolean ready,
  const jlong layout_id
) {
  yuri::ui::dispatcher.post([=] {
    deepal::DisplayCard::bounds(
      slot, token, { left, top, width, height }, ready == JNI_TRUE, layout_id
    );
  });
}

/** 托管卡片的会话状态在原生事件线程生效，触摸路由和镂空都只读这份状态。 */
JNIEXPORT void JNICALL Java_dev_deepal_desktop_Native_cardHosted(
  JNIEnv *,
  jobject,
  const jint slot,
  const jlong token,
  const jint state
) {
  yuri::ui::dispatcher.post([=] {
    deepal::DisplayCard::hosted(slot, token, state);
  });
}


} // extern "C"
#endif
