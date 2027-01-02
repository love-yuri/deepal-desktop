export module deepal.views.sr_framing;

import std;
import deepal.vehicle_control.vehicle_state;
import deepal.services.sr_frame;
import deepal.views.sr_camera;

export namespace deepal {

/** 镜头状态只影响取景，不控制车辆，也不代表已识别红灯。 */
enum class SrMode { Park, Drive, Wait };

/** 用显示时钟推进自主采样，单次回调最多生成一帧。 */
class SrCadence {
public:
  /**
   * 按上次目标时刻推进，漏过的周期不排队补画。
   * @param time_ns 显示刷新时间戳，单位纳秒
   * @param rate 期望的每秒采样数，必须为正
   * @return 本次刷新是否需要检查新画面
   */
  [[nodiscard]] bool due(const std::int64_t time_ns, const int rate) noexcept {
    const auto period = 1'000'000'000LL / rate;
    // 留出时钟量化和显示周期的小幅误差，防止 30 Hz 偶尔等到第三次刷新。
    constexpr std::int64_t kTolerance = 1'000'000;
    if (rate_ != rate || time_ns - next_ >= period) {
      rate_ = rate;
      next_ = time_ns;
    }
    if (time_ns + kTolerance < next_) {
      return false;
    }
    next_ += period;
    return true;
  }

private:
  std::int64_t next_ = 0; // 下一次目标显示时刻
  int rate_ = 0;          // 上次采样频率
};

/** 订阅车速和挡位决定自动机位。用户手动环绕时保留手势开始时的机位。 */
class SrFraming {
public:
  /**
   * 更新读数与机位。短暂停顿保持前向取景，停车后才抬高镜头。
   * @param gear 车辆选挡
   * @param kph 仪表车速订阅值，负数表示不可用
   * @param brake 制动灯是否点亮
   * @param red 当前感知到红灯
   * @param now 本机单调微秒
   */
  void update(Gear gear, int kph, bool brake, bool red, sr::Time now);

  /** 仪表订阅的显示值。 */
  [[nodiscard]] int speed() const {
    return speed_;
  }

  /** 当前目标机位。 */
  [[nodiscard]] SrMode mode() const {
    return mode_;
  }

  /** 是否需要继续计时或补间。 */
  [[nodiscard]] bool pending() const {
    return waiting_ || blending_;
  }

  /**
   * 按卡片实际宽度和当前机位计算投影，手动操作优先。
   * @param width 车辆卡片宽度
   * @param dt 距上帧的秒数
   * @param manual 是否正在手动观察
   * @param reduced 是否关闭动画
   * @return 本帧镜头
   */
  sr::Lens lens(float width, float dt, bool manual, bool reduced);

private:
  int speed_ = -1;                  // 最近一次有效的仪表显示值
  sr::Time zero_since_ = 0;         // 首次收到连续零速的时刻
  SrMode mode_ = SrMode::Park;      // 自动机位
  std::optional<sr::Lens> current_; // 正在使用的实际机位
  bool waiting_ = false;            // 等待持续停车
  bool blending_ = false;           // 当前机位尚未到达目标
};

} // namespace deepal

namespace deepal {

/**
 * 五档分屏镜头间连续插值。驻车看近处，行驶看远处，等灯保留前车与相邻车道。
 * @param width 当前可用宽度
 * @param mode 自动机位
 * @return 目标镜头
 */
sr::Lens scene_lens(const float width, const SrMode mode) {
  constexpr std::array<float, 5> widths { 744, 960, 1648, 1728, 2560 };
  constexpr sr::Lens lenses[][5] {
    { { 41, 16.8f, 73, .68f },
      { 40, 17.6f, 68, .68f },
      { 38, 18, 60, .69f },
      { 38, 18, 59, .69f },
      { 38, 18, 56, .69f } },
    { { 41, 21.2f, 27, .735f },
      { 40, 20.5f, 26.5f, .74f },
      { 38, 19.35f, 25, .74f },
      { 38, 19.65f, 25, .74f },
      { 38, 18.2f, 24.5f, .745f } },
    { { 41, 19.2f, 49, .705f },
      { 40, 19.5f, 47, .705f },
      { 38, 20, 44, .71f },
      { 38, 20, 43, .71f },
      { 38, 20, 41, .71f } }
  };
  const auto &row = lenses[static_cast<std::size_t>(mode)];
  for (std::size_t i = 1; i < widths.size(); ++i) {
    if (width <= widths[i]) {
      const auto &a = row[i - 1], &b = row[i];
      const float k = std::max(0.f, (width - widths[i - 1]) / (widths[i] - widths[i - 1]));
      return { std::lerp(a.fov, b.fov, k),
               std::lerp(a.distance, b.distance, k),
               std::lerp(a.pitch, b.pitch, k),
               std::lerp(a.anchor, b.anchor, k) };
    }
  }
  return row[widths.size() - 1];
}

void SrFraming::update(
  const Gear gear,
  const int kph,
  const bool brake,
  const bool red,
  const sr::Time now
) {
  // C518 驻车实测仪表会在 0 后连续数秒回报 1、2 km/h。只保留已收到的零速，
  // 首帧、不可用值和离开 P 挡后的读数直接使用原始订阅，起步无需等下一次回调。
  const bool parked_noise = gear == Gear::Park && speed_ == 0 && kph >= 1 && kph <= 3;
  if (!parked_noise) {
    if (kph == 0 && speed_ != 0) {
      zero_since_ = now;
    }
    speed_ = kph;
  }
  waiting_ = false;
  if (gear != Gear::Drive) {
    mode_ = gear == Gear::Unknown && speed_ > 0 ? SrMode::Drive : SrMode::Park;
    return;
  }
  if (speed_ != 0) {
    mode_ = SrMode::Drive;
    return;
  }
  // 一旦进入等灯机位，信号灯消失、变绿或松刹车都不抢先切回行驶机位。
  const sr::Time stop_delay = red ? 500000 : brake ? 1000000 : 2000000;
  if (mode_ == SrMode::Wait || now - zero_since_ >= stop_delay) {
    mode_ = SrMode::Wait;
  } else {
    waiting_ = true;
    mode_ = SrMode::Drive;
  }
}

sr::Lens SrFraming::lens(const float width, const float dt, const bool manual, const bool reduced) {
  const auto target = scene_lens(width, mode_);
  blending_ = false;
  if (!current_) {
    current_ = target;
  } else if (!manual) {
    const float k = reduced ? 1.f : 1.f - std::exp(-6.f * dt);
    const auto smooth = [&](const float from, const float to) {
      const float value = std::lerp(from, to, k);
      if (std::abs(value - to) < .0001f) {
        return to;
      }
      blending_ = true;
      return value;
    };
    auto &lens = *current_;
    lens = { smooth(lens.fov, target.fov),
             smooth(lens.distance, target.distance),
             smooth(lens.pitch, target.pitch),
             smooth(lens.anchor, target.anchor) };
  }
  return *current_;
}

} // namespace deepal
