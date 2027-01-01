// 展示夹具。所有目标均为显式模拟输入，永不用于补全 DDS。
export module deepal.services.sr_preview;

import std;
import deepal.services.sr_frame;

export namespace deepal::sr {

/**
 * 构造 Windows 排队场景，覆盖同向跟车、相邻车道大车和对向车流。
 * @param t 预览帧时间，单位为微秒
 * @return 仅用于预览和离屏验收的场景
 */
inline SceneFrame queue_scene(const Time t) {
  SceneFrame f;
  f.sequence = 1;
  f.received_us = t;
  f.measured_us = t;
  f.ego.speed_mps = 0;
  f.ego.brake = true;
  f.limit_kmh = 80;
  f.signals = { Signal::red, Signal::red, Signal::red };
  f.surfaces.push_back(
    { { { Point { -2.18f, 0, 40 }, Point { 12.85f, 0, 40 } },
        { Point { -2.18f, 0, -31 }, Point { 12.85f, 0, -31 } } } }
  );
  for (int i = 0; i < 5; ++i) {
    float x = (i - .5f) * 3.58f;
    f.markings.push_back(
      { i == 0 || i == 4 ? Mark::solid : Mark::dashed,
        Ink::white,
        .103f,
        { { x, 0, 35 }, { x, 0, -28 } },
        1.25f,
        3.8f,
        4.5f }
    );
  }
  f.markings.push_back(
    { Mark::guardrail, Ink::grey, .08f, { { -2.18f, 0, 38 }, { -2.18f, 0, -26 }, { -4, 0, -28 } } }
  );
  const auto put =
    [&](
      const Kind kind,
      const float x,
      const float forward,
      const float yaw = 0,
      const bool brake = false
    ) {
      Target v;
      v.id = std::uint32_t(f.targets.size() + 1);
      v.kind = kind;
      v.position = Point { x, 0, -forward };
      v.yaw = radians(yaw);
      v.brake = brake;
      f.targets.push_back(v);
    };
  // 自车与同车道前车的保险杠净距为 3 米，供各档镜头对照。
  constexpr auto kHalfLengths =
    .5f * (shapes[std::size_t(Kind::Ego)].length + shapes[std::size_t(Kind::Sedan)].length);
  put(Kind::Sedan, 0, kHalfLengths + 3.f, 0, true);
  put(Kind::Suv, -.08f, 15.1f);
  put(Kind::Sedan, .12f, -6.94f);
  put(Kind::Sedan, 3.62f, 0); // 同一纵向截面的邻车，核对不同宽度下的并排投影
  put(Kind::Sedan, 3.58f, 8.5f);
  put(Kind::Sedan, 3.68f, 15.46f, 0, true);
  put(Kind::LargeTruck, 3.59f, 25.f, 0, true);
  put(Kind::Suv, 3.67f, -5.4f);
  put(Kind::LargeBus, 7.19f, 5.6f, 0, true);
  put(Kind::Sedan, 7.07f, 16.82f, 0, true);
  put(Kind::BoxTruck, 7.23f, 24.79f);
  put(Kind::Sedan, 7.18f, -4.6f);
  put(Kind::Semi, 10.73f, 1.9f);
  put(Kind::BoxTruck, 10.65f, 16.2f);
  put(Kind::Sedan, 10.83f, -9.4f);
  put(Kind::Sedan, -13.4f, 12, 146);
  put(Kind::Sedan, -8.88f, 15.12f, 146);
  put(Kind::Suv, -17.2f, 8.19f, 146);
  put(Kind::Bus, -6.2f, 23.6f, 154);
  put(Kind::Rider, -12.4f, 29, -84);
  put(Kind::Rider, -15.5f, 29, -84);
  put(Kind::Person, -18.2f, 26.8f, -80);
  return f;
}

} // namespace deepal::sr
