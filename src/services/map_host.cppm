module;
#ifdef __ANDROID__
#include <android_native_app_glue.h>
#endif

export module deepal.map_host;

import std;
import deepal.android_host;

export namespace deepal {

/** 系统地图窗口桥，仅由原生事件循环线程调用。 */
class MapHost {
public:
  MapHost();

  /** 获取平台报告的实际嵌入状态。 */
  [[nodiscard]] bool embedded() const;

  /**
   * 请求在独立任务中打开导航。
   * @return 找到可启动的导航应用时为 true
   */
  bool launch() const;
};

} // namespace deepal

namespace deepal {

#ifdef __ANDROID__
std::atomic_bool showing = false;    // Android 主线程报告的当前状态

/**
 * 接收系统窗口可见状态。
 * @param visible 是否嵌入
 */
extern "C" JNIEXPORT void JNICALL Java_dev_deepal_desktop_DesktopActivity_setMapEmbedded(JNIEnv *, jobject, const jboolean visible) {
  showing = visible;
}

#endif

MapHost::MapHost() {
#ifdef __ANDROID__
  showing = false;
#endif
}

bool MapHost::embedded() const {
#ifdef __ANDROID__
  return showing.load();
#else
  return false;
#endif
}

bool MapHost::launch() const {
#ifdef __ANDROID__
  return invoke_host("launchMap", "()Z", nullptr);
#else
  return false;
#endif
}

} // namespace deepal
