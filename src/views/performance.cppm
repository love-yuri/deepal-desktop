module;
#ifdef __ANDROID__
#include <time.h>
#include <unistd.h>
#elif defined(_WIN32)
#define NOMINMAX
#include <windows.h>
#include <psapi.h>
#endif

export module deepal.views.performance;

import std;
import yuri.ui;
import yuri.platform;
import yuri.graphics;
import yuri.profiling;
import deepal.controls;
import deepal.app.scheduler;
import deepal.app.shell_state;
import deepal.services.apps;

using namespace yuri::ui;
using yuri::platform::MouseButton;
using layout::Alignment;

export namespace deepal {

/** 分屏区域内的非模态浮窗，复用座舱的秒级刷新。 */
class PerformanceMonitor final : public MouseWidget {
public:
  explicit PerformanceMonitor(Widget *parent);
  void place(float left, float top);
  void tick();

protected:
  bool on_mouse_press(MouseButton button, float left, float top) override;
  bool on_mouse_move(float, float) override;
  bool on_mouse_release(MouseButton button, float, float) override;
  void on_mouse_cancel(MouseButton) override;

private:
  Property<std::string> fps_, average_, peak_, draws_, cpu_, memory_;
  Property<std::string> nav_name_, nav_memory_, app_name_, app_memory_;
  Property<bool> dragging_;
  float offset_x_ = 0, offset_y_ = 0;
  std::optional<double> cpu_seconds_;
  Scheduler::Handle tick_handle_; // 浮窗可见期间每秒刷新
  std::chrono::steady_clock::time_point sampled_at_;
};

} // namespace deepal

namespace deepal {

/** 整个进程的累计 CPU 秒数，包含所有线程的用户态和内核态。 */
std::optional<double> process_seconds() {
#ifdef __ANDROID__
  timespec time {};
  if (clock_gettime(CLOCK_PROCESS_CPUTIME_ID, &time) == 0)
    return time.tv_sec + time.tv_nsec * 1e-9;
#elif defined(_WIN32)
  FILETIME created, exited, kernel, user;
  if (GetProcessTimes(GetCurrentProcess(), &created, &exited, &kernel, &user)) {
    const auto ticks = [](FILETIME t) { return (std::uint64_t(t.dwHighDateTime) << 32) | t.dwLowDateTime; };
    return (ticks(kernel) + ticks(user)) * 1e-7;
  }
#endif
  return std::nullopt;
}

std::optional<double> resident_mib() {
#ifdef __ANDROID__
  std::ifstream statm("/proc/self/statm");
  std::uint64_t total, resident;
  const long page = sysconf(_SC_PAGESIZE);
  if (page > 0 && statm >> total >> resident) return resident * double(page) / 1048576.;
#elif defined(_WIN32)
  PROCESS_MEMORY_COUNTERS usage {};
  if (K32GetProcessMemoryInfo(GetCurrentProcess(), &usage, sizeof(usage)))
    return usage.WorkingSetSize / 1048576.;
#endif
  return std::nullopt;
}

PerformanceMonitor::PerformanceMonitor(Widget *parent) : MouseWidget(parent) {
  const auto row = [](const auto &name, const Property<std::string> &value, bool highlight = false) {
    return dsl::HBox().height(highlight ? 64 : 50)(
      label(name, style::kCaption, style::kSecondary, style::kSecondaryDark)
        .width(282).content_align(Alignment::CenterLeft),
      label(value, highlight ? style::kTitle : style::kBody, highlight ? style::kLink : style::kInk,
            highlight ? style::kLinkDark : style::kInkDark, highlight).content_align(Alignment::CenterRight)
    );
  };
  dsl::Layers()(
    dsl::Border().radius(36).background(style::rule()).padding(3)(
      dsl::Border().radius(33).background(style::surface()).padding(30, 16)(
        dsl::VBox()(
          dsl::HBox(14).height(style::kHit)(
            dsl::Border().fixed_size(56, 8).radius(4).vcenter()
              .background(dragging_.map([](bool active) { return active ? style::kPrimary : 0xff8194adu; })),
            label("性能监控", style::kBody, style::kInk, style::kInkDark, true).content_align(Alignment::CenterLeft),
            close_button([] { shell().performance = false; })
          ),
          dsl::Border().height(2).background(style::rule()),
          row("渲染帧率", fps_, true),
          row("平均帧耗时", average_),
          row("最大帧耗时", peak_),
          row("绘制调用", draws_),
          row("桌面 CPU", cpu_),
          dsl::Border().height(2).background(style::rule()),
          label("常驻内存 · RSS", style::kCaption, style::kInk, style::kInkDark, true)
            .height(52).content_align(Alignment::CenterLeft),
          row("deepal-desktop", memory_),
          row(nav_name_, nav_memory_),
          row(app_name_, app_memory_)
        )
      )
    )
  ).mount(this);
  move(64, 40);
  bind(shell().performance, [this](bool open) {
    if (!open) on_mouse_cancel(MouseButton::Left);
    set_visible(open);
    cpu_seconds_.reset();
    // 只在浮窗可见时按秒采样，关闭即取消。
    tick_handle_ = {};
    if (open) {
      tick();
      tick_handle_ = scheduler().every(kClockTick, [this] {
        tick();
      });
    }
  });
}

void PerformanceMonitor::tick() {
  if (!visible()) return;
  // 按需重绘时，帧间隔的倒数会在一段动画结束后仍然偏高。直接数最近一秒的帧。
  const auto snapshot = yuri::profiling::render_stats->snapshot();
  const auto frame = std::ranges::find(snapshot.windows, "deepal-desktop", &yuri::profiling::WindowStats::title);
  const bool found = frame != snapshot.windows.end();
  const bool active = found && frame->active;
  fps_ = found ? std::format("{} FPS", frame->sampled_frames) : "不可用";
  average_ = active ? std::format("{:.2f} ms", frame->frame_ms) : "不可用";
  peak_ = active ? std::format("{:.2f} ms", frame->max_frame_ms) : "不可用";
  draws_ = active ? std::format("{} 次/帧", frame->counters.draw_calls) : "不可用";

  const auto now = std::chrono::steady_clock::now();
  const auto seconds = process_seconds();
  const double elapsed = std::chrono::duration<double>(now - sampled_at_).count();
  if (!seconds) cpu_ = "不可用";
  else if (cpu_seconds_ && elapsed > 0 && *seconds >= *cpu_seconds_)
    cpu_ = std::format("{:.1f}%", (*seconds - *cpu_seconds_) * 100. / elapsed);
  else cpu_ = "采样中";
  cpu_seconds_ = seconds;
  sampled_at_ = now;
  const auto memory = resident_mib();
  memory_ = memory ? std::format("{:.1f} MiB", *memory) : "不可用";
  auto [nav, nav_rss, app, app_rss] = apps().card_memory();
  nav_name_ = std::move(nav);
  nav_memory_ = std::move(nav_rss);
  app_name_ = std::move(app);
  app_memory_ = std::move(app_rss);
}

void PerformanceMonitor::place(float left, float top) {
  constexpr float kWidth = 580, kHeight = 596;
  if (width() != kWidth || height() != kHeight) resize(kWidth, kHeight);
  move(std::clamp(left, 0.f, std::max(0.f, parent_->width() - kWidth)),
       std::clamp(top, 0.f, std::max(0.f, parent_->height() - kHeight)));
}

bool PerformanceMonitor::on_mouse_press(MouseButton button, float, float) {
  if (button != MouseButton::Left || has_mouse_grab()) return true;
  // 窗口指针使用逻辑像素，换算到父布局的设计坐标后再记录偏移。
  const auto cursor = parent_->map_from_ancestor(&window().content(), window().cursor_position());
  offset_x_ = cursor.x - x();
  offset_y_ = cursor.y - y();
  dragging_ = true;
  grab_mouse();
  return true;
}

bool PerformanceMonitor::on_mouse_move(float, float) {
  if (!has_mouse_grab()) return false;
  const auto cursor = parent_->map_from_ancestor(&window().content(), window().cursor_position());
  place(cursor.x - offset_x_, cursor.y - offset_y_);
  return true;
}

bool PerformanceMonitor::on_mouse_release(MouseButton button, float, float) {
  if (button == MouseButton::Left) on_mouse_cancel(button);
  return true;
}

void PerformanceMonitor::on_mouse_cancel(MouseButton) {
  if (has_mouse_grab()) release_mouse();
  dragging_ = false;
}

} // namespace deepal
