#include <android/log.h>
#include <android_native_app_glue.h>
#include <cerrno>
#include <cstdlib>
#include <jni.h>
#include <unistd.h>

import yuri.platform.android;

/**
 * 绑定平台宿主。
 * @param host 当前原生活动
 */
extern "C" void bind_android_activity(ANativeActivity *host);

/** 应用的无参 main，由构建系统在 Android 上重命名。 */
int deepal_main();

/** 在 C++ 全局对象打开相对路径的文件之前，切换到 Activity 准备的目录。 */
__attribute__((constructor(101))) static void enter_files_directory() {
  const char *const path = std::getenv("YURI_FILES_DIR");
  if (path == nullptr || ::chdir(path) != 0) {
    __android_log_assert(
      nullptr,
      "DeepalDesktop",
      "无法进入应用私有目录：path=%s errno=%d",
      path != nullptr ? path : "(null)",
      errno
    );
  }
}

/**
 * 查询当前 NativeActivity 是否是重复入口的占位实例。
 * @param env 事件循环线程的 JNI 环境
 * @param activity 当前原生活动对应的 Java 对象
 * @return 仅处理生命周期、不创建原生窗口时返回 true
 */
bool is_shell_only(JNIEnv *const env, const jobject activity) {
  if (env == nullptr || activity == nullptr) {
    return false;
  }
  const auto type = env->GetObjectClass(activity); // 当前宿主类
  bool shell = false;                              // 查不到标记时按普通入口处理
  if (type != nullptr) {
    const auto method = env->GetMethodID(type, "isShellOnly", "()Z"); // 重复入口判断
    if (method != nullptr) {
      shell = env->CallBooleanMethod(activity, method) == JNI_TRUE;
    }
    env->DeleteLocalRef(type);
  }
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
  }
  return shell;
}

/**
 * 在 NativeActivity 的事件循环线程执行应用入口。
 * @param app 当前 Activity 的原生状态
 */
void android_main(android_app *const app) {
  // 胶水线程独立于 Java 主线程。整个事件循环只附加一次，触摸和布局回调仍各用独立 JNI 局部栈。
  auto *const vm = app->activity->vm; // 宿主进程虚拟机
  JNIEnv *env = nullptr;              // 只在当前线程使用
  const bool attached =
    vm != nullptr && vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) == JNI_EDETACHED
    && vm->AttachCurrentThread(&env, nullptr) == JNI_OK; // 仅在本次附加成功时负责分离
  if (!is_shell_only(env, app->activity->clazz)) {
    yuri::platform::android::set_application(app);
    bind_android_activity(app->activity);
    deepal_main();
    bind_android_activity(nullptr);
    yuri::platform::android::set_application(nullptr);
    if (!app->destroyRequested) {
      ANativeActivity_finish(app->activity);
    }
  }
  if (attached) {
    vm->DetachCurrentThread();
  }
  // 主动退出和占位入口都必须继续响应胶水命令，直至系统确认销毁。
  while (!app->destroyRequested) {
    void *data = nullptr;                                         // 胶水事件源
    const int id = ALooper_pollOnce(-1, nullptr, nullptr, &data); // 消息类别
    if (id == LOOPER_ID_MAIN || id == LOOPER_ID_INPUT) {
      auto *const source = static_cast<android_poll_source *>(data); // 胶水生命周期或输入事件
      if (source != nullptr && source->process != nullptr) {
        source->process(app, source);
      }
    }
  }
}
