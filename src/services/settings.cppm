// 桌面设置服务：导航引导条、系统状态栏和原厂车速悬浮控件的开关状态。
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

/** 桌面设置开关。属性均在 UI 线程读写，平台上报经 native_bridge 切到 UI 线程。 */
class SettingsService {
public:
  Property<bool> guide_bar { false };      // 是否显示原厂底栏导航引导条，未保存时默认关闭
  Property<bool> system_bar { false };     // 是否显示原厂顶部系统状态栏，未保存时默认关闭
  Property<bool> speed_overlay { false };  // 是否启用原厂车速与告警悬浮控件，未保存时默认关闭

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

  /**
   * 应用平台上报的设置状态位。
   * @param flags bit0 导航引导条，bit1 系统状态栏，bit2 原厂车速悬浮控件
   */
  void publish(int flags);

  /** 创建服务；Windows 预览使用本地默认状态。 */
  SettingsService();
};

SettingsService &settings();

} // namespace deepal

namespace deepal {

SettingsService::SettingsService() {}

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

void SettingsService::publish(const int flags) {
  guide_bar = (flags & 1) != 0;
  system_bar = (flags & 2) != 0;
  speed_overlay = (flags & 4) != 0;
}

SettingsService &settings() {
  return *yuri::injector->get_required_service<SettingsService>();
}

} // namespace deepal
