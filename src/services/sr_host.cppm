module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.sr_host;

import std;
import deepal.android_host;

export namespace deepal {

/** 平台报告的车辆 SR 状态，编号与 SrHost.kt 的报告值一致。 */
enum class SrState : std::uint8_t { Missing, Connecting, Live, Failed };

/** 车辆 SR 画面桥，仅由原生事件循环线程调用。 */
class SrHost {
public:
  /** 复位平台报告的状态和最近一次布局。 */
  SrHost();

  /**
   * 更新 SR 画面的可用物理区域。
   * @param left 左边界
   * @param top 上边界
   * @param width 宽度
   * @param height 高度
   * @param visible 是否允许展示
   */
  void place(int left, int top, int width, int height, bool visible);

  /** 获取平台报告的实际状态，桌面端恒为 Missing。 */
  [[nodiscard]] SrState state() const;
};

} // namespace deepal

namespace deepal {

#ifdef __ANDROID__
std::atomic<SrState> status {SrState::Connecting}; // Android 主线程报告的当前状态
std::array<int, 5> last_bounds {};                // 当前 Activity 最近一次收到的布局

/**
 * 接收平台报告的 SR 状态。
 * @param state 状态编号，与 SrState 一致
 */
extern "C" JNIEXPORT void JNICALL Java_dev_deepal_desktop_DesktopActivity_setSrState(JNIEnv *, jobject, const jint state) {
  if (state < 0 || state > static_cast<jint>(SrState::Failed)) return;
  status.store(static_cast<SrState>(state));
}
#endif

SrHost::SrHost() {
#ifdef __ANDROID__
  last_bounds = {};
  status = SrState::Connecting;
#endif
}

void SrHost::place(const int left, const int top, const int width, const int height, const bool visible) {
#ifdef __ANDROID__
  const std::array<int, 5> next = visible ? std::array<int, 5>{left, top, width, height, 1} : std::array<int, 5>{};
  if (next == last_bounds) return;
  const jvalue args[] = {{.i = left}, {.i = top}, {.i = width}, {.i = height}, {.z = static_cast<jboolean>(visible)}};
  if (invoke_host("placeSr", "(IIIIZ)Z", args)) last_bounds = next;
#endif
}

SrState SrHost::state() const {
#ifdef __ANDROID__
  return status.load();
#else
  return SrState::Missing;
#endif
}

} // namespace deepal
