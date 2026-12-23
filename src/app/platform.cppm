module;
#ifdef __ANDROID__
#include <android_native_app_glue.h>
#endif

export module deepal.app.platform;

import std;

#ifdef __ANDROID__
namespace deepal {

std::shared_mutex host_mutex; // 宿主绑定独占，并发 JNI 调用共享
ANativeActivity *host = nullptr; // 当前原生活动，事件循环结束后清空

/**
 * 绑定当前事件循环的 Activity，循环结束立即解绑。
 * @param activity 新活动，空指针表示解绑
 */
extern "C" void bind_android_activity(ANativeActivity *activity) {
  const std::unique_lock lock(host_mutex);
  host = activity;
}

/**
 * 在独立 JNI 局部栈中调用平台服务，不把 JNIEnv 跨线程缓存。
 * @param run 使用 JNIEnv 和 Activity 执行的回调
 */
export bool with_host(const std::function<bool(JNIEnv *, jobject)> &run) {
  // 与解绑串行，确保后台加载任务在 Activity 销毁前离开 JNI。
  const std::shared_lock lock(host_mutex);
  if (!host) return false;
  auto *const vm = host->vm;
  JNIEnv *env = nullptr;
  const bool attach = vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) == JNI_EDETACHED;
  if (attach && vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return false;
  if (!env) return false;
  bool ok = false;
  if (env->PushLocalFrame(16) == JNI_OK) {
    ok = run(env, host->clazz);
    env->PopLocalFrame(nullptr);
  }
  if (env->ExceptionCheck()) {
    env->ExceptionDescribe();
    env->ExceptionClear();
    ok = false;
  }
  if (attach) vm->DetachCurrentThread();
  return ok;
}

/** 调用返回布尔值的宿主实例方法。 */
export bool invoke_host(const char *method, const char *signature, const jvalue *args) {
  return with_host([&](JNIEnv *env, jobject activity) {
    const auto type = env->GetObjectClass(activity);
    const auto id = type ? env->GetMethodID(type, method, signature) : nullptr;
    return id && env->CallBooleanMethodA(activity, id, args);
  });
}

} // namespace deepal
#endif
