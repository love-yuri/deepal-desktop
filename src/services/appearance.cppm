// 系统外观：日夜模式、动画开关和字体缩放。启动时同步读取一次，之后由平台在配置变化时推送。

module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.services.appearance;

import std;
import yuri.core;
import yuri.ui;
import deepal.app.platform;

export namespace deepal {

using yuri::ui::Property;

/** 系统外观偏好。Android 由平台上报驱动；Windows 预览由时钟入口切换。 */
class AppearanceService {
public:
  Property<bool> dark { false };          // 当前主题
  Property<bool> reduce_motion { false }; // 系统关闭了动画
  Property<float> text_scale { 1.f };     // 系统字体缩放，1 表示不缩放

  /** 同步读取一次平台外观；Android 在首帧之前调用，之后的更新由配置变化事件推送。 */
  void refresh();

  /**
   * 写入平台外观位。
   * @param flags bit0 深色，bit1 关闭动画，bit8 起为字体缩放百分比
   */
  void apply(int flags);

#ifdef _WIN32
  /** Windows 预览没有系统设置，点击时钟切换日夜。 */
  void toggle_theme() {
    dark = !dark.get();
  }
#endif
};

AppearanceService &appearance();

} // namespace deepal

namespace deepal {

void AppearanceService::refresh() {
#ifdef __ANDROID__
  with_host([this](JNIEnv *env, jobject activity) {
    const auto id = env->GetMethodID(env->GetObjectClass(activity), "appearance", "()I");
    if (!id) {
      return false;
    }
    apply(env->CallIntMethod(activity, id));
    return true;
  });
#endif
}

void AppearanceService::apply(const int flags) {
  dark = (flags & 1) != 0;
  reduce_motion = (flags & 2) != 0;
  text_scale = static_cast<float>(flags >> 8) / 100.f;
}

AppearanceService &appearance() {
  return *yuri::injector->get_required_service<AppearanceService>();
}

} // namespace deepal
