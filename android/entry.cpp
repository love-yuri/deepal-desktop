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
 * @param app 当前 Activity 的原生状态
 */
bool is_shell_only(android_app *const app) {
  JavaVM *const vm = app->activity->vm;
  if (vm == nullptr || app->activity->clazz == nullptr) {
    return false;
  }
  JNIEnv *env = nullptr;
  bool attached = false;
  const jint state = vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6);
  if (state == JNI_EDETACHED) {
    if (vm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
      return false;
    }
    attached = true;
  }
  bool shell = false;
  if (env != nullptr) {
    jclass type = env->GetObjectClass(app->activity->clazz);
    if (type != nullptr) {
      const auto method = env->GetMethodID(type, "isShellOnly", "()Z");
      if (method != nullptr) {
        shell = env->CallBooleanMethod(app->activity->clazz, method) == JNI_TRUE;
      }
      if (env->ExceptionCheck()) {
        env->ExceptionClear();
      }
      env->DeleteLocalRef(type);
    }
    if (attached) {
      vm->DetachCurrentThread();
    }
  }
  return shell;
}

/**
 * 在 NativeActivity 的事件循环线程执行应用入口。
 * @param app 当前 Activity 的原生状态
 */
void android_main(android_app *const app) {
  if (is_shell_only(app)) {
    // 重复入口的占位实例：只处理胶水的生命周期命令，让 NativeActivity 的回调不会卡住，
    // 不创建第二套原生界面。
    while (!app->destroyRequested) {
      void *data = nullptr;
      const int id = ALooper_pollOnce(-1, nullptr, nullptr, &data);
      if (id == LOOPER_ID_MAIN || id == LOOPER_ID_INPUT) {
        auto *const source = static_cast<android_poll_source *>(data);
        if (source != nullptr && source->process != nullptr) {
          source->process(app, source);
        }
      }
    }
    return;
  }
  yuri::platform::android::set_application(app);
  bind_android_activity(app->activity);
  deepal_main();
  bind_android_activity(nullptr);
  yuri::platform::android::set_application(nullptr);
  if (app->destroyRequested) return;

  // 主动退出时 finish 是异步的，主线程仍会等待胶水线程确认暂停、停止和销毁。
  ANativeActivity_finish(app->activity);
  while (!app->destroyRequested) {
    void *data = nullptr;
    const int id = ALooper_pollOnce(-1, nullptr, nullptr, &data);
    if (id == LOOPER_ID_MAIN || id == LOOPER_ID_INPUT) {
      auto *const source = static_cast<android_poll_source *>(data);
      source->process(app, source);
    }
  }
}
