// 应用内唯一的定时入口：周期任务和延时任务都登记到这里，回调在 UI 线程执行。
// 定时由 yuri 的定时器驱动；业务代码不再各自创建定时器，也不为轮询单独开线程。

export module deepal.app.scheduler;

import std;
import yuri.core;
import yuri.ui;

export namespace deepal {

/** 定时任务调度器。到期任务投递到 UI 线程执行，登记可以在任意线程。 */
class Scheduler {
public:
  /**
   * 定时任务句柄，不可复制。
   * 析构或 cancel() 之后任务不再执行；已经投递到 UI 队列但还没执行的那一次也会被丢弃。
   */
  class Handle {
  public:
    Handle() = default;
    Handle(const Handle &) = delete;
    Handle &operator=(const Handle &) = delete;
    Handle(Handle &&other) noexcept;
    Handle &operator=(Handle &&other) noexcept;
    ~Handle();

    /** 取消任务，重复调用没有副作用。 */
    void cancel() noexcept;

    /** 任务是否仍会执行。 */
    [[nodiscard]] bool pending() const noexcept {
      return alive_ && alive_->load();
    }

  private:
    friend class Scheduler;
    Handle(std::uint32_t id, const std::shared_ptr<std::atomic<bool>> &alive);

    std::uint32_t id_ = 0;                     // yuri 定时器里的任务编号，0 表示没有任务
    std::shared_ptr<std::atomic<bool>> alive_; // 任务是否仍然有效，与投递出去的闭包共享
  };

  /** 每隔 period 执行一次，首次在 period 之后。 */
  [[nodiscard]] Handle every(std::chrono::milliseconds period, std::function<void()> task);

  /** delay 之后执行一次。 */
  [[nodiscard]] Handle after(std::chrono::milliseconds delay, std::function<void()> task);

private:
  /** 登记任务；repeat 为真时周期执行。 */
  Handle add(bool repeat, std::chrono::milliseconds time, std::function<void()> task);
};

/** 全局调度器。 */
Scheduler &scheduler();

} // namespace deepal

namespace deepal {

Scheduler::Handle::Handle(const std::uint32_t id, const std::shared_ptr<std::atomic<bool>> &alive) :
  id_(id), alive_(alive) {
}

Scheduler::Handle::Handle(Handle &&other) noexcept : id_(std::exchange(other.id_, 0)), alive_(std::move(other.alive_)) {
}

Scheduler::Handle &Scheduler::Handle::operator=(Handle &&other) noexcept {
  if (this != &other) {
    cancel();
    id_ = std::exchange(other.id_, 0);
    alive_ = std::move(other.alive_);
  }
  return *this;
}

Scheduler::Handle::~Handle() {
  cancel();
}

void Scheduler::Handle::cancel() noexcept {
  if (alive_) {
    alive_->store(false);
    if (id_ != 0) {
      yuri::timer::cancel(id_);
    }
  }
  alive_.reset();
  id_ = 0;
}

Scheduler::Handle Scheduler::every(const std::chrono::milliseconds period, std::function<void()> task) {
  return add(true, period, std::move(task));
}

Scheduler::Handle Scheduler::after(const std::chrono::milliseconds delay, std::function<void()> task) {
  return add(false, delay, std::move(task));
}

Scheduler::Handle
Scheduler::add(const bool repeat, const std::chrono::milliseconds time, std::function<void()> task) {
  const auto alive = std::make_shared<std::atomic<bool>>(true);
  // 定时器线程只负责转交；是否执行在 UI 线程再判断一次，取消之后已投递的那一次也不会运行。
  const auto fire = [alive, task = std::move(task)] {
    yuri::ui::dispatcher.post([alive, task] {
      if (alive->load()) {
        task();
      }
    });
  };
  const auto milliseconds = static_cast<std::uint64_t>(std::max<std::int64_t>(time.count(), 1));
  const auto id = repeat ? yuri::timer::interval(milliseconds, fire) : yuri::timer::timeout(milliseconds, fire);
  return Handle(id, alive);
}

Scheduler &scheduler() {
  static Scheduler instance;
  return instance;
}

} // namespace deepal
