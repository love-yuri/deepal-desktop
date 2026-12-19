// 车辆数据缓存：Kotlin 在后台线程读取车机数据并经 JNI 写入，界面线程只读取快照。

module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.vehicle_data;

import std;

export namespace deepal {

/** 车辆数据快照。读不到的数据：数值成员为 -1，挡位为空串。 */
struct VehicleData {
  int range_km{-1};         // 剩余续航里程，km
  int battery{-1};          // 动力电池电量，%
  int minutes{-1};          // 本次行驶时间，min
  float trip_km{-1.f};      // 本次行驶里程，km
  float consumption{-1000.f};  // 平均电耗，kWh/100km，允许负值，-1000 表示未上报
  std::string gear;         // 当前挡位：P、R、N、D 或 1~9，无数据为空
  int locked{-1};           // 车锁：1 全部上锁，0 有车门未锁，-1 未知
  int lamps{-1};            // 前大灯：1 开启，0 关闭，-1 未知
  std::optional<int> outside; // 车外摄氏温度，允许负值
  std::string diagnostic;     // 数据源和权限诊断
  bool operator==(const VehicleData &) const = default;
};

/** 车辆数据源。界面线程调用 snapshot() 读取缓存，不做任何阻塞的车机访问。 */
class VehicleSource {
public:
  /** 返回最近一次缓存的数据快照。 */
  VehicleData snapshot() const;

#ifdef _WIN32

  /** 切换演示门锁并返回新状态。 */
  bool toggle_lock();

  /** 切换演示大灯并返回新状态。 */
  bool toggle_lamps();

private:
  VehicleData sample_ {428, 82, 48, 32.6f, 12.8f, "P", 0, 1, 26}; // Windows 演示数据
#endif
};

} // namespace deepal

namespace deepal {

#ifdef __ANDROID__
std::mutex cache_mutex; // 保护采样线程写入与界面线程读取
VehicleData cache;      // 最近一次采样，未收到数据时全部缺省

/**
 * Kotlin 后台线程把已换算单位的车辆数据写入缓存。
 * @param range_km 剩余续航里程，km，无数据为 -1
 * @param battery 动力电池电量，%，无数据为 -1
 * @param gear 挡位字符编码，无数据为 -1
 * @param locked 车锁：1 全部上锁，0 有车门未锁，-1 未知
 * @param lamps 前大灯：1 开启，0 关闭，-1 未知
 * @param outside 车外温度，最小整数表示未知
 */
extern "C" JNIEXPORT void JNICALL Java_dev_deepal_desktop_VehicleData_publish(
  JNIEnv *env, jobject, jint range_km, jint battery, jint minutes, jfloat trip, jfloat consumption,
  jint gear, jint locked, jint lamps, jint outside, jstring diagnostic
) {
  const char *text = env->GetStringUTFChars(diagnostic, nullptr);
  if (!text) return;
  const std::lock_guard lock {cache_mutex};
  cache = {range_km, battery, minutes, trip, consumption, gear > 0 ? std::string(1, static_cast<char>(gear)) : "",
           locked, lamps, std::nullopt, text};
  if (outside != std::numeric_limits<int>::min()) cache.outside = outside;
  env->ReleaseStringUTFChars(diagnostic, text);
}

#endif

VehicleData VehicleSource::snapshot() const {
#if defined(__ANDROID__)
  const std::lock_guard lock {cache_mutex};
  return cache;
#elif defined(_WIN32)
  return sample_;
#else
  return {};
#endif
}

#ifdef _WIN32
bool VehicleSource::toggle_lock() {
  sample_.locked = sample_.locked == 0 ? 1 : 0;  // 只在 0 与 1 之间切换，不落入未知状态
  return sample_.locked != 0;
}

bool VehicleSource::toggle_lamps() {
  sample_.lamps = sample_.lamps == 1 ? 0 : 1;
  return sample_.lamps != 0;
}
#endif

} // namespace deepal
