module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.climate;

import std;
import deepal.android_host;

export namespace deepal {

/** 温度按半度存储；-1 表示未读到，开关 0/1 分别表示关/开，内循环 2 表示自动。 */
struct ClimateData {
  int driver = -1, passenger = -1, fan = -1;
  int front = -1, rear = -1, ac = -1, power = -1, recirc = -1;
  int writable = 0; // 低八位顺序对应上面八个字段
  std::string diagnostic;
  std::array<int, 8> steps {1, 1, 1, 1, 1, 1, 1, 1}; // 各项单次调节的界面单位步长
  bool can_change(int ClimateData::*field) const {
    constexpr int ClimateData::*fields[] = {&ClimateData::driver, &ClimateData::passenger, &ClimateData::fan, &ClimateData::front,
                                           &ClimateData::rear, &ClimateData::ac, &ClimateData::power, &ClimateData::recirc};
    const auto index = std::ranges::find(fields, field) - fields;
    return index < 8 && this->*field >= 0 && (writable & (1 << index));
  }
  bool operator==(const ClimateData &) const = default;
};

/** 一条异步控制失败；只用于回退预测值并提示，不代表车辆状态。 */
struct ClimateError {
  std::string key;
  int target = -1;
  std::string message;
};

ClimateData climate_snapshot();

/**
 * 请求把一项空调设置为界面目标值。命令只发送一次，读回由轮询独立完成。
 * @param key 空调字段名
 * @param target 界面单位的目标值
 */
bool climate_command(std::string_view key, int target);

/** 取出并清空最近的控制失败。 */
std::vector<ClimateError> take_climate_errors();

} // namespace deepal

namespace deepal {

std::mutex climate_mutex;
#ifdef __ANDROID__
std::mutex climate_error_mutex;
std::vector<ClimateError> climate_errors;
#endif
#ifdef _WIN32
// Windows 预览沿用设计稿；这些初值和交互不会编入车机 APK。
ClimateData climate_cache {.driver = 47, .passenger = 48, .fan = 3, .front = 0, .rear = 0, .ac = 1,
                           .power = 1, .recirc = 0, .writable = 255, .diagnostic = "Windows 设计预览"};
#else
ClimateData climate_cache;
#endif

#ifdef __ANDROID__
/** 发布一轮完整读回值，不混入指令目标。 */
extern "C" JNIEXPORT void JNICALL Java_dev_deepal_desktop_Climate_publish(JNIEnv *env, jobject, jintArray data, jint mask, jstring status, jintArray step_data) {
  if (env->GetArrayLength(data) != 8 || env->GetArrayLength(step_data) != 8) return;
  jint v[8];
  jint s[8];
  env->GetIntArrayRegion(data, 0, 8, v);
  env->GetIntArrayRegion(step_data, 0, 8, s);
  const char *text = env->GetStringUTFChars(status, nullptr);
  if (!text) return;
  const std::lock_guard lock {climate_mutex};
  ClimateData next {v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], mask, text};
  for (int i = 0; i < 8; ++i) next.steps[i] = s[i];
  climate_cache = std::move(next);
  env->ReleaseStringUTFChars(status, text);
}

/** 发布一次控制失败，由界面线程在下次同步时提示并回退。 */
extern "C" JNIEXPORT void JNICALL Java_dev_deepal_desktop_Climate_error(JNIEnv *env, jobject, jstring key, jint target, jstring message) {
  const char *key_text = env->GetStringUTFChars(key, nullptr);
  const char *message_text = env->GetStringUTFChars(message, nullptr);
  if (key_text && message_text) {
    const std::lock_guard lock {climate_error_mutex};
    climate_errors.push_back({key_text, target, message_text});
  }
  if (key_text) env->ReleaseStringUTFChars(key, key_text);
  if (message_text) env->ReleaseStringUTFChars(message, message_text);
}
#endif

ClimateData climate_snapshot() {
  const std::lock_guard lock {climate_mutex};
  return climate_cache;
}

std::vector<ClimateError> take_climate_errors() {
#ifdef __ANDROID__
  const std::lock_guard lock {climate_error_mutex};
  std::vector<ClimateError> result;
  result.swap(climate_errors);
  return result;
#else
  return {};
#endif
}

bool climate_command(const std::string_view key, const int target) {
#ifdef __ANDROID__
  return with_host([&](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "climateCommand", "(Ljava/lang/String;I)Z");
    return id && env->CallBooleanMethod(activity, id, env->NewStringUTF(std::string(key).c_str()), target);
  });
#elif defined(_WIN32)
  const std::lock_guard lock {climate_mutex};
  auto &data = climate_cache;
  if (key == "driver" || key == "passenger") {
    if (target < 35 || target > 65) return false;
    auto &zone = key == "driver" ? data.driver : data.passenger;
    zone = target;
  } else if (key == "fan") {
    if (target < 0 || target > 8) return false;
    data.fan = target;
  } else if (key == "front" || key == "rear" || key == "ac" || key == "power" || key == "recirc") {
    if (target < 0 || target > 1) return false;
    if (key == "front") data.front = target;
    else if (key == "rear") data.rear = target;
    else if (key == "ac") data.ac = target;
    else if (key == "power") data.power = target;
    else data.recirc = target;
  } else return false;
  return true;
#else
  return false;
#endif
}

} // namespace deepal
