// 展示夹具。所有目标均为显式模拟输入，永不用于补全 DDS。
export module deepal.services.sr_preview;

import std;
import deepal.services.sr_frame;

export namespace deepal::sr {

inline SceneFrame queue_scene(Time t) {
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
  f.markings.push_back({ Mark::curb, Ink::grey, .19f, { { -2.18f, 0, 38 }, { -2.18f, 0, -31 } } });
  const auto put = [&](Kind kind, float x, float forward, float yaw = 0, bool brake = false) {
    Target v;
    v.id = std::uint32_t(f.targets.size() + 1);
    v.kind = kind;
    v.position = Point { x, 0, -forward };
    v.yaw = radians(yaw);
    v.brake = brake;
    f.targets.push_back(v);
  };
  put(Kind::sedan, .02f, 8.67f, 0, true);
  put(Kind::suv, -.08f, 15.1f);
  put(Kind::sedan, .12f, -6.94f);
  put(Kind::sedan, 3.62f, 1.81f);
  put(Kind::sedan, 3.58f, 8.5f);
  put(Kind::sedan, 3.68f, 15.46f, 0, true);
  put(Kind::box_truck, 3.59f, 23.11f);
  put(Kind::suv, 3.67f, -5.4f);
  put(Kind::van, 7.19f, 3.63f);
  put(Kind::sedan, 7.21f, 10.06f, 0, true);
  put(Kind::sedan, 7.07f, 16.82f, 0, true);
  put(Kind::box_truck, 7.23f, 24.79f);
  put(Kind::sedan, 7.18f, -3.24f);
  put(Kind::semi, 10.73f, 1.9f);
  put(Kind::box_truck, 10.65f, 16.2f);
  put(Kind::sedan, 10.83f, -9.4f);
  put(Kind::sedan, -13.4f, 12, 146);
  put(Kind::sedan, -8.88f, 15.12f, 146);
  put(Kind::suv, -17.2f, 8.19f, 146);
  put(Kind::van, -4.68f, 20.58f, 146);
  put(Kind::rider, -5.25f, 29, -84);
  put(Kind::rider, -9.14f, 29, -84);
  put(Kind::person, -11.7f, 26.8f, -80);
  return f;
}

} // namespace deepal::sr
