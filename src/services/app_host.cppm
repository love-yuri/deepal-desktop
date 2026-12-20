module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.app_host;

import std;
import deepal.android_host;

export namespace deepal {

/** 启动目标精确到 Activity，避免同包多个入口互相覆盖。 */
struct AppEntry {
  std::string label;
  std::string component;
};

enum class AppState { Waiting, Visible, External };

/** 应用目录和当前卡片共用 Android 宿主。 */
class AppHost {
public:
  /** 重新枚举当前用户可启动的应用。 */
  static std::vector<AppEntry> list();

  /** 返回系统加载的图标 PNG。 */
  static std::string icon(const std::string &component);

  /** 选择目标；空串会释放应用卡片。 */
  bool select(const std::string &component);

  /** 请求独立启动当前目标。 */
  static bool launch();

  /** 导航与应用卡片各一组名称和常驻内存，仅读取后台缓存。 */
  static std::array<std::string, 4> card_memory();

  /** 读取实际出画状态。 */
  static AppState state();
};
} // namespace deepal

namespace deepal {

#ifdef __ANDROID__
std::atomic<AppState> app_state = AppState::Waiting;

extern "C" JNIEXPORT void JNICALL Java_dev_deepal_desktop_DesktopActivity_setAppState(JNIEnv *, jobject, jint value) {
  app_state = value == 1 ? AppState::Visible : AppState::External;
}

/** 标签使用标准 UTF-8 而非 JNI Modified UTF-8，避免含扩展字符的应用名损坏。 */
std::string read_bytes(JNIEnv *env, jbyteArray bytes) {
  if (!bytes) return {};
  std::string result(env->GetArrayLength(bytes), '\0');
  env->GetByteArrayRegion(bytes, 0, static_cast<jsize>(result.size()), reinterpret_cast<jbyte *>(result.data()));
  env->DeleteLocalRef(bytes);
  return result;
}
#endif

std::array<std::string, 4> AppHost::card_memory() {
  std::array<std::string, 4> result {"导航卡片", "未嵌入", "应用卡片", "未嵌入"};
#ifdef __ANDROID__
  const bool ok = with_host([&](JNIEnv *env, jobject activity) {
    const auto method = env->GetMethodID(env->GetObjectClass(activity), "cardMemory", "()[[B");
    if (!method) return false;
    const auto rows = static_cast<jobjectArray>(env->CallObjectMethod(activity, method));
    if (!rows || env->GetArrayLength(rows) != 4) return false;
    for (int i = 0; i < 4; ++i)
      result[i] = read_bytes(env, static_cast<jbyteArray>(env->GetObjectArrayElement(rows, i)));
    return true;
  });
  if (!ok) result = {"导航卡片", "不可用", "应用卡片", "不可用"};
#endif
  return result;
}

std::vector<AppEntry> AppHost::list() {
  std::vector<AppEntry> items;
#ifdef __ANDROID__
  with_host([&](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "appList", "()[[B");
    if (!id) return false;
    const auto array = static_cast<jobjectArray>(env->CallObjectMethod(activity, id));
    if (!array) return false;
    const auto count = env->GetArrayLength(array);
    const auto at = [&](int i) { return read_bytes(env, static_cast<jbyteArray>(env->GetObjectArrayElement(array, i))); };
    for (int i = 0; i + 1 < count; i += 2) items.push_back({at(i), at(i + 1)});
    return true;
  });
#endif
  return items;
}

std::string AppHost::icon(const std::string &component) {
  std::string bytes;
#ifdef __ANDROID__
  with_host([&](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "appIcon", "(Ljava/lang/String;)[B");
    if (!id) return false;
    const auto name = env->NewStringUTF(component.c_str());
    bytes = read_bytes(env, static_cast<jbyteArray>(env->CallObjectMethod(activity, id, name)));
    return true;
  });
#endif
  return bytes;
}

bool AppHost::select(const std::string &component) {
#ifdef __ANDROID__
  const bool ok = with_host([&](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "selectApp", "(Ljava/lang/String;)Z");
    return id && env->CallBooleanMethod(activity, id, env->NewStringUTF(component.c_str()));
  });
  if (ok) {
    app_state = AppState::Waiting;
  }
  return ok;
#else
  return false;
#endif
}

bool AppHost::launch() {
#ifdef __ANDROID__
  return invoke_host("launchApp", "()Z", nullptr);
#else
  return false;
#endif
}

AppState AppHost::state() {
#ifdef __ANDROID__
  return app_state.load();
#else
  return AppState::External;
#endif
}


} // namespace deepal
