module;
#ifdef __ANDROID__
#include <android_native_app_glue.h>
#endif

export module deepal.map_host;

import std;

export namespace deepal {

/** 系统地图窗口桥，仅由原生事件循环线程调用。 */
class MapHost {
public:
  /**
   * 更新地图的可用物理区域。
   * @param left 左边界
   * @param top 上边界
   * @param width 宽度
   * @param height 高度
   * @param visible 是否允许展示
   */
  void place(int left, int top, int width, int height, bool visible);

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
ANativeActivity *activity = nullptr; // 仅在原生主循环内有效
std::atomic_bool showing = false;    // Android 主线程报告的当前状态
std::array<int, 5> last_bounds {};   // 当前 Activity 最近一次收到的布局

/**
 * 随原生主循环绑定或解绑宿主。
 * @param host 当前 Activity
 */
extern "C" void bind_map_activity(ANativeActivity *const host) {
  activity = host;
  showing = false;
  last_bounds = {};
}

/**
 * 接收系统窗口可见状态。
 * @param visible 是否嵌入
 */
extern "C" JNIEXPORT void JNICALL Java_dev_deepal_desktop_DesktopActivity_setMapEmbedded(JNIEnv *, jobject, const jboolean visible) {
  showing = visible;
}

/**
 * 在胶水线程使用线程独立的 JNI 环境调用宿主。
 * @param method 方法名
 * @param signature JNI 签名
 * @param args 原始参数
 */
bool invoke_host(const char *const method, const char *const signature, const jvalue *const args) {
  if (!activity) return false;
  auto *const vm = activity->vm;
  JNIEnv *env = nullptr;
  const bool attach = vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) == JNI_EDETACHED;
  if (attach && vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return false;
  if (!env) return false;
  const auto type = env->GetObjectClass(activity->clazz);
  const auto id = type ? env->GetMethodID(type, method, signature) : nullptr;
  const bool ok = id && env->CallBooleanMethodA(activity->clazz, id, args);
  if (env->ExceptionCheck()) env->ExceptionClear();
  if (type) env->DeleteLocalRef(type);
  if (attach) vm->DetachCurrentThread();
  return ok;
}
#endif

void MapHost::place(const int left, const int top, const int width, const int height, const bool visible) {
#ifdef __ANDROID__
  const std::array<int, 5> next = visible ? std::array<int, 5>{left, top, width, height, 1} : std::array<int, 5>{};
  if (next == last_bounds) return;
  const jvalue args[] = {{.i = left}, {.i = top}, {.i = width}, {.i = height}, {.z = static_cast<jboolean>(visible)}};
  if (invoke_host("placeMap", "(IIIIZ)Z", args)) last_bounds = next;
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
