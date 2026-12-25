// 桌面设置服务：导航引导条、系统状态栏、原厂车速悬浮控件、开机自启和默认桌面。
// Android 由 Kotlin 持久化并应用平台设置后上报实际状态；Windows 预览只切换本地状态。

module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.services.settings;

import std;
import yuri.core;
import yuri.ui;
import deepal.app.platform;

export namespace deepal {

using yuri::Signal;
using yuri::ui::Property;

/** 可选的系统桌面应用。 */
struct DesktopEntry {
  std::string label;   // 界面显示名称
  std::string package; // 系统包名
  bool operator==(const DesktopEntry &) const = default;
};

/** 桌面设置开关。属性均在 UI 线程读写，平台上报经 native_bridge 切到 UI 线程。 */
class SettingsService {
public:
  Property<bool> guide_bar { false };      // 是否显示原厂底栏导航引导条，未保存时默认关闭
  Property<bool> system_bar { false };     // 是否显示原厂顶部系统状态栏，未保存时默认关闭
  Property<bool> speed_overlay { false };  // 是否启用原厂车速与告警悬浮控件，未保存时默认关闭
  Property<bool> boot_start { false };     // 车机启动后是否自动打开深蓝桌面，未保存时默认关闭
  Property<std::string> default_desktop;   // 当前系统默认桌面包名，平台上报前为空

  /** 设置操作失败的提示文字；UI 线程发射。 */
  Signal<const std::string &> messages;

  /** 启动时把已保存的窗口和原厂桌面状态同步到平台。 */
  void apply();

  /** 切换是否显示导航引导条：关闭发送隐藏广播，开启发送显示广播。 */
  void set_guide_bar(bool visible);

  /** 切换是否显示系统状态栏。 */
  void set_system_bar(bool visible);

  /** 切换是否启用原厂车速悬浮控件。 */
  void set_speed_overlay(bool visible);

  /** 切换车机启动后是否自动打开深蓝桌面。 */
  void set_boot_start(bool enabled);

  /**
   * 请求切换系统默认桌面；结果以平台回读后上报的 default_desktop 为准。
   * @param package 目标桌面包名
   */
  void set_default_desktop(const std::string &package);

  /** 枚举本机可选的默认桌面；Android 只返回设备实际带 HOME 分类的应用。 */
  [[nodiscard]] std::vector<DesktopEntry> desktops() const;

  /**
   * 应用平台上报的设置状态位。
   * @param flags bit0 导航引导条，bit1 系统状态栏，bit2 原厂车速悬浮控件，bit3 开机自启
   */
  void publish(int flags);

  /**
   * 上报当前系统默认桌面。
   * @param package 当前默认桌面包名
   */
  void publish_desktop(std::string package);

  /** 创建服务；Windows 预览使用本地默认状态。 */
  SettingsService();
};

SettingsService &settings();

} // namespace deepal

namespace deepal {

SettingsService::SettingsService() {
#ifdef _WIN32
  default_desktop = "com.tinnove.launcher";
#endif
}

void SettingsService::apply() {
#ifdef __ANDROID__
  invoke_host("applyDesktopSettings", "()Z", nullptr);
#endif
}

void SettingsService::set_guide_bar(const bool visible) {
  guide_bar = visible;
#ifdef __ANDROID__
  jvalue arg {};
  arg.z = visible ? JNI_TRUE : JNI_FALSE;
  invoke_host("setGuideBar", "(Z)Z", &arg);
#endif
}

void SettingsService::set_system_bar(const bool visible) {
  system_bar = visible;
#ifdef __ANDROID__
  jvalue arg {};
  arg.z = visible ? JNI_TRUE : JNI_FALSE;
  invoke_host("setSystemStatusBar", "(Z)Z", &arg);
#endif
}

void SettingsService::set_speed_overlay(const bool visible) {
  speed_overlay = visible;
#ifdef __ANDROID__
  jvalue arg {};
  arg.z = visible ? JNI_TRUE : JNI_FALSE;
  invoke_host("setSpeedOverlay", "(Z)Z", &arg);
#endif
}

void SettingsService::set_boot_start(const bool enabled) {
  boot_start = enabled;
#ifdef __ANDROID__
  jvalue arg {};
  arg.z = enabled ? JNI_TRUE : JNI_FALSE;
  invoke_host("setBootStart", "(Z)Z", &arg);
#endif
}

void SettingsService::set_default_desktop(const std::string &package) {
#ifdef __ANDROID__
  with_host([&](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "setDefaultDesktop", "(Ljava/lang/String;)Z");
    if (!id) {
      return false;
    }
    const auto name = env->NewStringUTF(package.c_str());
    if (!name) {
      return false;
    }
    const bool ok = env->CallBooleanMethod(activity, id, name);
    env->DeleteLocalRef(name);
    return ok;
  });
#else
  default_desktop = package;
#endif
}

std::vector<DesktopEntry> SettingsService::desktops() const {
  std::vector<DesktopEntry> items;
#ifdef __ANDROID__
  with_host([&](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "desktopList", "()[[B");
    if (!id) {
      return false;
    }
    const auto array = static_cast<jobjectArray>(env->CallObjectMethod(activity, id));
    if (!array) {
      return false;
    }
    const auto read = [&](const jint index) {
      const auto bytes = static_cast<jbyteArray>(env->GetObjectArrayElement(array, index));
      if (!bytes) {
        return std::string();
      }
      std::string value(env->GetArrayLength(bytes), '\0');
      env->GetByteArrayRegion(
        bytes, 0, static_cast<jsize>(value.size()), reinterpret_cast<jbyte *>(value.data())
      );
      env->DeleteLocalRef(bytes);
      return value;
    };
    const jint count = env->GetArrayLength(array);
    for (jint i = 0; i + 1 < count; i += 2) {
      items.push_back({read(i), read(i + 1)});
    }
    env->DeleteLocalRef(array);
    return true;
  });
#else
  items = {{"原厂桌面", "com.tinnove.launcher"}, {"深蓝桌面", "dev.deepal.desktop"}};
#endif
  return items;
}

void SettingsService::publish(const int flags) {
  guide_bar = (flags & 1) != 0;
  system_bar = (flags & 2) != 0;
  speed_overlay = (flags & 4) != 0;
  boot_start = (flags & 8) != 0;
}

void SettingsService::publish_desktop(std::string package) {
  default_desktop = std::move(package);
}

SettingsService &settings() {
  return *yuri::injector->get_required_service<SettingsService>();
}

} // namespace deepal
