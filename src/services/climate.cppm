module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.climate;

import std;
import deepal.android_host;

export namespace deepal {

/** 温度按半度存储；-1 表示未读到，开关 0/1 分别表示关/开。 */
struct ClimateData {
  int driver = -1, passenger = -1, fan = -1;
  int front = -1, rear = -1, ac = -1, power = -1, recirc = -1;
  std::string diagnostic;
  bool operator==(const ClimateData &) const = default;
};

ClimateData climate_snapshot();
bool climate_command(std::string_view key, int delta);

} // namespace deepal

namespace deepal {

std::mutex climate_mutex;
#ifdef _WIN32
// Windows 预览沿用设计稿；这些初值和交互不会编入车机 APK。
ClimateData climate_cache {.driver = 47, .passenger = 47, .fan = 3, .front = 0, .diagnostic = "Windows 设计预览"};
#else
ClimateData climate_cache;
#endif

#ifdef __ANDROID__
/** 发布一轮完整读回值，不混入指令目标。 */
extern "C" JNIEXPORT void JNICALL Java_dev_deepal_desktop_Climate_publish(JNIEnv *env, jobject, jintArray data, jstring status) {
  if (env->GetArrayLength(data) != 8) return;
  jint v[8];
  env->GetIntArrayRegion(data, 0, 8, v);
  const char *text = env->GetStringUTFChars(status, nullptr);
  if (!text) return;
  const std::lock_guard lock {climate_mutex};
  climate_cache = {v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], text};
  env->ReleaseStringUTFChars(status, text);
}
#endif

ClimateData climate_snapshot() {
  const std::lock_guard lock {climate_mutex};
  return climate_cache;
}

bool climate_command(const std::string_view key, const int delta) {
#ifdef __ANDROID__
  return with_host([&](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "climateCommand", "(Ljava/lang/String;I)Z");
    return id && env->CallBooleanMethod(activity, id, env->NewStringUTF(std::string(key).c_str()), delta);
  });
#elif defined(_WIN32)
  const std::lock_guard lock {climate_mutex};
  auto &data = climate_cache;
  if (key == "driver" || key == "passenger") {
    auto &zone = key == "driver" ? data.driver : data.passenger;
    zone = std::clamp(zone + delta, 32, 64);
  } else if (key == "fan") data.fan = std::clamp(data.fan + delta, 0, 8);
  else if (key == "front") data.front = 1 - data.front;
  else return false;
  return true;
#else
  return false;
#endif
}

} // namespace deepal
