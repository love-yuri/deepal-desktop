export module deepal.tests.sr_card;

import std;
import yuri.ui;
import yuri.graphics;
import deepal.constants.layout;
import deepal.views.deck;
import deepal.views.split;
import deepal.views.dock;
import deepal.views.vehicle;
import deepal.views.sr_framing;
import deepal.views.sr_camera;
import deepal.views.sr_scene;
import deepal.views.sr_road;
import deepal.views.status_bar;
import deepal.views.sheets;
import deepal.app.shell_state;
import deepal.vehicle_control.drive_assist;
import deepal.services.appearance;
import deepal.vehicle_control.vehicle_state;
import deepal.services.sr_frame;
import deepal.services.sr_data_source;
import deepal.services.sr_dds_decoder;
import deepal.services.sr_timeline;

namespace ui = yuri::ui;

namespace deepal::tests {

/**
 * 从智驾提示的原始报文检查冷启动限速、车型区分和读数过期。
 * @return 只有已核对车型上状态有效的当前路段限速可进入场景
 */
bool has_valid_speed_limits() {
  constexpr auto kCalibration = sr::calibration_for_model("C518");
  const auto packet = [](const float code, const std::uint8_t status) {
    // ACC 设定 75、当前限速档位、下一路段档位 24 同时出现，三者不能串用。
    sr::Bytes bytes { 10, 21, 10, 5, 13, 0, 0, 150, 66, 66, 12, 13 };
    bytes.append_range(std::bit_cast<std::array<std::uint8_t, 4>>(code));
    bytes.insert(bytes.end(), { 40, status, 61, 0, 0, 192, 65 });
    return sr::Packet { .stream = sr::Stream::tips,
                        .encoding = sr::Encoding::protobuf,
                        .arrival = 100,
                        .body = std::move(bytes) };
  };
  const auto sample = packet(10, 1);
  const auto frame = sr::decode(sample, kCalibration).frame;
  if (
    frame.limit_kmh != 50 || sr::decode(sample).frame.limit_kmh
    || sr::decode(sample, sr::calibration_for_model("other")).frame.limit_kmh
    || sr::decode(packet(1, 1), kCalibration).frame.limit_kmh != 5
    || sr::decode(packet(32, 1), kCalibration).frame.limit_kmh != 160
  ) {
    return false;
  }
  for (const float code :
       { 0.f, -1.f, 10.5f, 33.f, 254.f, 255.f, std::numeric_limits<float>::quiet_NaN() }) {
    if (sr::decode(packet(code, 1), kCalibration).frame.limit_kmh) {
      return false;
    }
  }
  for (const auto &bytes : { sr::Bytes { 10, 7, 66, 5, 13, 0, 0, 32, 65 }, // 缺少状态
                             sr::Bytes { 10, 9, 66, 7, 40, 1, 61, 0, 0, 192, 65 } }) {
    auto missing = sample;
    missing.body = bytes;
    if (sr::decode(missing, kCalibration).frame.limit_kmh) {
      return false;
    }
  }
  sr::Timeline timeline(sr::Stream::tips);
  if (
    !timeline.push(sample.stream, frame) || timeline.sample(sample.arrival).limit_kmh != 50
    || timeline.sample(sample.arrival + 1000001).limit_kmh
  ) {
    return false;
  }
  auto invalid = packet(10, 0);
  invalid.arrival += 33000;
  return timeline.push(invalid.stream, sr::decode(invalid, kCalibration).frame)
         && !timeline.sample(invalid.arrival).limit_kmh
         && !sr::decode(packet(10, 2), kCalibration).frame.limit_kmh;
}

/**
 * 核对单个正向目标的网格实际外廓、地面支点与实例变换。
 * @param frame 已提交的场景
 * @param z 目标中心纵坐标
 * @param shape 原厂车型的固定尺寸
 * @return 目标未被二次缩放且网格居中贴地
 */
bool has_fixed_size(
  const yuri::graphics::scene::Frame &frame,
  const float z,
  const sr::Shape &shape
) {
  for (const auto &group : frame.groups) {
    if (group.mesh->transparent || group.instances.size() != 1) {
      continue;
    }
    const auto &item = group.instances.front();
    if (item.axis_z.w != z) {
      continue;
    }
    const auto extent = [&](const auto axis, const float low, const float high) {
      const auto [a, b] = std::ranges::minmax_element(group.mesh->vertices, {}, [&](const auto &v) {
        return v.position.*axis;
      });
      return std::abs(a->position.*axis - low) < .0001f
             && std::abs(b->position.*axis - high) < .0001f;
    };
    return item.axis_x.x == 1 && item.axis_y.y == 1 && item.axis_z.z == 1
           && extent(&sr::Point::x, -.5f * shape.width, .5f * shape.width)
           && extent(&sr::Point::y, 0, shape.height)
           && extent(&sr::Point::z, -.5f * shape.length, .5f * shape.length);
  }
  return false;
}

/**
 * 从目标流的原始字段开始检查车型、零值省略、时间线过滤与三档网格提交。
 * @return 只有具备有效 ID、位置和车型的目标进入场景
 */
bool has_valid_vehicles() {
  using sr::Kind;
  const auto sample = [](sr::Bytes bytes) {
    sr::Packet packet { .stream = sr::Stream::objects,
                        .encoding = sr::Encoding::protobuf,
                        .arrival = 100,
                        .body = std::move(bytes) };
    sr::Timeline timeline(sr::Stream::objects);
    timeline.push(packet.stream, sr::decode(packet).frame);
    return timeline.sample(packet.arrival);
  };
  sr::SceneRenderer renderer("resources/sr");
  // 原车根节点在车身中心后 1.385 米，镜头距目标中心 20 米，中心截面高度正好 40 米。
  constexpr float kOrigin = 1.385f;
  const yuri::graphics::scene::Camera camera {
    .eye = { 0, 1, kOrigin + 4 }, .target = { 0, 1, kOrigin - 16 }, .fov_y = sr::radians(90)
  };
  constexpr std::pair<std::uint8_t, Kind> kCases[] {
    { 1, Kind::Sedan },      { 2, Kind::Suv },         { 3, Kind::Truck }, { 4, Kind::Bus },
    { 5, Kind::TwoWheeler }, { 7, Kind::Person },      { 10, Kind::Cone }, { 19, Kind::Scooter },
    { 27, Kind::Rider },     { 28, Kind::MiniCar },    { 29, Kind::Van },  { 31, Kind::Truck },
    { 32, Kind::LargeBus },  { 33, Kind::LargeTruck }, { 42, Kind::Bus }
  };
  static_assert(sr::shapes[std::size_t(Kind::Truck)].length == 7.993f);
  for (const auto &[type, kind] : kCases) {
    // ID 1，纵距 16 米。横距和朝向均按 proto3 省略，长度显式为零。
    const auto frame = sample({ 10, 15, 48, 1, 56, type, 93, 0, 0, 128, 65, 149, 1, 0, 0, 0, 0 });
    if (frame.targets.size() != 1) {
      return false;
    }
    const auto &v = frame.targets.front();
    if (
      v.kind != kind || v.source_type != type || v.yaw != 0 || v.position->x != 0
      || v.position->z != kOrigin - 16 || v.length
    ) {
      return false;
    }
    // 固定目标和镜头，按车高反推视口高度，让投影覆盖三档模型。
    constexpr float kHeights[] { 200, 80, 32 };
    const auto &shape = sr::shapes[std::size_t(kind)];
    auto measured = frame;
    measured.targets.front().length = 11.96f;
    measured.targets.front().width = 2.77f;
    measured.targets.front().height = 3.69f;
    for (unsigned lod = 0; lod < std::size(kHeights); ++lod) {
      renderer.clear_history();
      const auto height = kHeights[lod] * 40.f / shape.height;
      const auto rendered = renderer.make(measured, camera, height, height, .033f);
      if (
        renderer.visibility.drawn != 1 || renderer.visibility.lod[lod] != 1
        || !has_fixed_size(*rendered, kOrigin - 16, shape) || !renderer.unchanged(frame)
        || renderer.make(frame, camera, height, height, .033f) != rendered
      ) {
        return false;
      }
    }
  }
  const auto side = sample(
    {
      10,  21, 48, 1,  56, 32, 101, 0,   0,  128, 64,                    // 纵距省略，横距 4 米
      149, 1,  0,  0,  64, 65, 157, 1,   0,  0,   32, 64,                // 实测长宽 12 × 2.5 米
      10,  4,  48, 2,  56, 33,                                           // 坐标全零
      10,  7,  56, 33, 93, 0,  0,   128, 65,                             // 缺少 ID
      10,  9,  48, 3,  56, 99, 93,  0,   0,  128, 65,                    // 未知车型
      10,  14, 48, 4,  56, 1,  93,  174, 71, 177, 63, 101, 0, 0, 64, 192 // 右侧 3 米，纵距 1.385 米
    }
  );
  return side.targets.size() == 2 && side.targets[0].position->x == -4
         && side.targets[0].position->z == kOrigin && side.targets[0].length == 12
         && side.targets[0].width == 2.5f && side.targets[1].position->x == 3
         && side.targets[1].position->z == 0;
}

/**
 * 从道路原报文检查护栏和车辆共用原点，坏点不能被横杆跨接。
 * @return 道路边缘、护栏、路沿和墙的分类与三维提交均正确
 */
bool has_valid_boundaries() {
  namespace sc = yuri::graphics::scene;
  constexpr sr::Mark kTypes[] {
    sr::Mark::solid, sr::Mark::guardrail, sr::Mark::curb, sr::Mark::wall
  };
  for (std::uint8_t type = 11; type <= 14; ++type) {
    // 横向两段，第一段从左侧 2 米到 4 米，第二段从 8 米到 10 米。纵距均省略。
    sr::Bytes road { 10, 50, 10, 48, 16, type };
    for (const double left : { 2., 4., 8., 10. }) {
      if (left == 8.) {
        road.insert(road.end(), { 10, 0 }); // 空 PointM 断开两段
      }
      road.insert(road.end(), { 10, 9, 9 }); // PointM.pos_y 为小端 double
      road.append_range(std::bit_cast<std::array<std::uint8_t, 8>>(left));
    }
    const auto data = sr::decode(
      { .stream = sr::Stream::road, .encoding = sr::Encoding::protobuf, .body = std::move(road) }
    );
    const auto &marks = data.frame.markings;
    if (marks.size() != 2 || !std::ranges::all_of(marks, [&](const sr::Marking &m) {
          return m.kind == kTypes[type - 11] && m.points.size() == 2 && m.points[0].z == 1.385f;
        })) {
      return false;
    }
    sc::Frame frame;
    sr::draw_road(frame, data.frame, false);
    int beams = 0, posts = 0;
    for (const auto &group : frame.groups) {
      for (const auto &part : group.instances) {
        if (part.axis_z.w != 1.385f) {
          continue;
        }
        if (part.axis_x.w < -4 && part.axis_x.w > -8) {
          return false;
        }
        beams += std::abs(part.axis_z.x) == 2;
        posts += part.axis_y.y == 1;
      }
    }
    const int expected = type == 12 ? 4 : 0;
    if (beams != expected || posts != expected) {
      return false;
    }
  }
  return true;
}

/**
 * 投影真实车模顶点，量取等灯时两车外轮廓的垂直留白，排除地面阴影。
 * @param width 卡片宽度
 * @return 3 米净距对应的像素间隔
 */
float waiting_gap(const int width) {
  namespace sc = yuri::graphics::scene;
  constexpr float kHeight = 1184;
  const float aspect = width / kHeight;
  SrFraming view;
  view.update(Gear::Drive, 0, true, true, 100);
  view.update(Gear::Drive, 0, true, true, 500100);
  sr::Orbit orbit;
  const auto camera = orbit.step({}, view.lens(width, .1f, false, true), aspect, .1f, {}, true);
  const auto u = sc::uniforms(camera, {}, aspect);
  const auto &ego = sr::shapes[std::size_t(sr::Kind::Ego)];
  const auto &lead = sr::shapes[std::size_t(sr::Kind::Sedan)];
  const float distance = 3.f + (ego.length + lead.length) * .5f;
  float front = 1, rear = 0;
  const auto body = yuri::graphics::gltf::load("resources/sr/models/ego_0.glb");
  for (const auto &part : body.parts) {
    for (const auto &v : part.mesh->vertices) {
      front = std::min(front, sc::project(u, v.position).y);
    }
  }
  // 桌面网格会在加载时匹配车型外廓，必须量取实际提交的顶点。
  sr::SceneRenderer renderer("resources/sr");
  sr::SceneFrame data;
  data.targets.push_back(
    { .id = 1, .kind = sr::Kind::Sedan, .position = sr::Point { 0, 0, -distance }, .yaw = 0 }
  );
  const auto scene = renderer.make(data, camera, width, kHeight, .033f);
  for (const auto &group : scene->groups) {
    if (!group.mesh->transparent && group.instances.front().axis_z.w == -distance) {
      for (const auto &v : group.mesh->vertices) {
        rear = std::max(rear, sc::project(u, v.position - sr::Point { 0, 0, distance }).y);
      }
    }
  }
  return (front - rear) * kHeight;
}

/**
 * 从驻车侧视逐像素拖到俯视上限再反向拖回，检查自车在画面中的移动速度。
 * @param width 卡片宽度
 * @param reduced 是否禁用动画
 * @return 每拖动一个像素时自车投影中心的最大位移，单位为像素
 */
float max_drag_step(const int width, const bool reduced) {
  constexpr float kHeight = 1184;
  SrFraming view;
  const auto lens = view.lens(width, .1f, false, true);
  sr::Orbit orbit;
  orbit.pose(lens, 76.f, lens.pitch, lens.distance);
  orbit.begin();
  float center = lens.anchor;
  float peak = 0;
  for (const float dy : { 1.f, -1.f }) {
    for (int i = 0; i < 400; ++i) {
      orbit.drag(0, dy, width, kHeight);
      const auto camera =
        orbit.step({}, lens, width / kHeight, 1.f / 60, { 328 / kHeight }, reduced);
      peak = std::max(peak, std::abs(camera.center.y - center) * kHeight);
      center = camera.center.y;
    }
  }
  return peak;
}

/**
 * 以单调钟验证停车抖动、起步、等灯、回正和异常读数，避免用真实等待模拟车速。
 * @return 自动机位和仪表显示是否符合预期
 */
bool has_valid_framing() {
  SrFraming view;
  // 没有收到真实零速前，不能按 P 挡猜测速度。
  view.update(Gear::Park, 1, false, false, 10);
  if (view.speed() != 1) {
    return false;
  }
  view.update(Gear::Park, 0, false, false, 100);
  const auto parked = view.lens(744, .1f, false, true);
  sr::Time now = 1000000;
  for (const int kph : { 1, 1, 1, 2, 2, 1, 1, 0, 1 }) {
    view.update(Gear::Park, kph, false, false, now);
    if (view.speed() != 0 || view.mode() != SrMode::Park || parked.anchor < .67f) {
      return false;
    }
    now += 600000;
  }
  // 同一订阅值，切 D 后立即显示 1。未知、倒挡、制动中缓行都不套驻车规则。
  view.update(Gear::Drive, 1, true, false, now);
  if (view.speed() != 1 || view.mode() != SrMode::Drive) {
    return false;
  }
  view.update(Gear::Drive, 0, true, true, now);
  view.update(Gear::Drive, 0, true, true, now + 500000);
  if (view.mode() != SrMode::Wait) {
    return false;
  }
  view.update(Gear::Drive, 1, false, false, now + 500001);
  if (view.speed() != 1 || view.mode() != SrMode::Drive) {
    return false;
  }
  view.update(Gear::Drive, 0, true, false, now + 600000);
  view.update(Gear::Drive, 0, true, false, now + 1100000);
  if (view.mode() != SrMode::Drive) {
    return false;
  }
  view.update(Gear::Drive, 0, true, false, now + 1600000);
  if (view.mode() != SrMode::Wait) {
    return false;
  }
  view.update(Gear::Park, -1, false, false, now + 1700000);
  if (view.speed() != -1) {
    return false;
  }
  view.update(Gear::Park, 0, false, false, now + 1800000);
  view.update(Gear::Reverse, 2, false, false, now + 1800001);
  if (view.speed() != 2) {
    return false;
  }
  const auto before = sr::now_us();
  sr::Orbit orbit;
  orbit.begin();
  orbit.drag(180, -120, 744, 1184);
  orbit.release(true);
  orbit.step({}, parked, .63f, .1f, {}, true, before + 4999999);
  if (!orbit.manual || orbit.yaw == 0) {
    return false;
  }
  orbit.step({}, parked, .63f, .1f, {}, true, sr::now_us() + 5000000);
  return !orbit.manual && orbit.yaw == 0 && orbit.pitch == 0;
}

/**
 * 检查每路独立过期、空帧和恢复。
 * @return 数据链路的时间边界是否正确
 */
bool has_valid_timeline() {
  sr::Timeline timeline(sr::Stream::objects);
  sr::SceneFrame frame;
  frame.received_us = 100;
  timeline.push(sr::Stream::objects, frame);
  frame.received_us = 600000;
  frame.signals = { sr::Signal::red };
  timeline.push(sr::Stream::lights, frame);
  const auto interrupted = timeline.state(1000101);
  return timeline.state(1000100) == sr::Connection::running
         && interrupted == sr::Connection::interrupted
         && timeline.sample(1000101).signals.size() == 1 && timeline.sample(1600001).signals.empty()
         && timeline.push(sr::Stream::objects, { .received_us = 2000000 })
         && timeline.state(2000001) == sr::Connection::running;
}

/**
 * 只比较三维场景中央区域，避免把车速变化误判成机位切换。
 * @param image 车辆卡片截图
 * @return 中央采样点的颜色
 */
std::vector<std::uint8_t> scene_pixels(const yuri::graphics::Image &image) {
  std::vector<std::uint8_t> pixels;
  const auto rgba = image.pixels();
  for (int y = 390; y < 1080; y += 4) {
    for (int x = image.width() / 2 - 200; x < image.width() / 2 + 200; x += 4) {
      pixels.push_back(rgba[4 * (y * image.width() + x)]);
    }
  }
  return pixels;
}

/**
 * 采样仪表圆环，分别检查道路限速与巡航速度的显隐。
 * @param image 当前车辆卡片
 * @param offset 圆环中心相对卡片中心的偏移
 * @return 区域内红色通道的采样
 */
std::vector<std::uint8_t> ring_pixels(const yuri::graphics::Image &image, const int offset) {
  std::vector<std::uint8_t> result;
  const auto rgba = image.pixels();
  const int cx = image.width() / 2 + offset;
  for (int y = 94; y < 194; y += 2) {
    for (int x = cx - 50; x < cx + 50; x += 2) {
      result.push_back(rgba[4 * (y * image.width() + x)]);
    }
  }
  return result;
}

/**
 * 沿标牌四周检查红色外环，避免把巡航描边或场景中的尾灯误当作限速。
 * @param image 当前卡片或桌面截图
 * @param cx 标牌中心横坐标
 * @param cy 标牌中心纵坐标
 * @return 标牌一圈是否均为红色
 */
bool has_red_ring(const yuri::graphics::Image &image, const int cx, const int cy) {
  const auto pixels = image.pixels();
  for (int i = 0; i < 24; ++i) {
    const float angle = i * sr::pi / 12;
    const int x = cx + std::lround(47 * std::cos(angle));
    const int y = cy + std::lround(47 * std::sin(angle));
    const auto p = 4 * (y * image.width() + x);
    if (pixels[p] < 190 || pixels[p + 1] > 110 || pixels[p + 2] > 110) {
      return false;
    }
  }
  return true;
}

/**
 * 挂载真实分屏和两条常驻栏。旋转视角后，屏幕上下边缘也应随三维场景变化。
 * @param directory 验收截图目录
 * @return 换位、切换布局与全屏延伸是否正确
 */
bool check_sr_layout(const std::filesystem::path &directory) {
  auto root = std::make_unique<ui::Widget>(nullptr);
  Deck *deck = nullptr;
  ui::dsl::Layers()(
    ui::dsl::Component<Deck>()
      .margin(ui::layout::Insets(0, kTopBarHeight, 0, kDockHeight))
      .ref(deck),
    ui::dsl::Component<StatusBar>()
      .height(kTopBarHeight)
      .valignment(ui::layout::VerticalAlignment::Top),
    ui::dsl::Component<Dock>().height(kDockHeight).valignment(ui::layout::VerticalAlignment::Bottom)
  )
    .mount(root.get());
  ui::WindowBase host(std::move(root));
  host.on_focus_changed(true);
  host.on_resize(kDesignWidth, kDesignHeight);
  appearance().dark = false;
  drive_assist().speed_limit_kph = 120;
  const auto capture = [&](const std::string_view name, const int center) {
    ui::advance(host);
    auto image = ui::capture(host, appearance().dark.get() ? 0xff151a28 : 0xffe5ebf3);
    if (
      !image || !image->save_png((directory / std::format("layout-{}.png", name)).string())
      || !has_red_ring(*image, center - 180, kTopBarHeight + 144)
    ) {
      return yuri::graphics::ImagePtr {};
    }
    return image;
  };
  const auto drag = [&](const int x, const int y, const int to) {
    host.on_pointer_enter(x, y);
    host.on_pointer_button(ui::MouseButton::Left, true, x, y);
    host.on_pointer_motion(to, y);
    host.on_pointer_button(ui::MouseButton::Left, false, to, y);
    host.on_pointer_leave();
  };
  if (!capture("triple", 404)) {
    return false;
  }
  drag(404, 138, 1280);
  if (!capture("reordered", 1280)) {
    return false;
  }
  deck->select(Garage, Mode::WideLeft);
  if (!capture("double", 856)) {
    return false;
  }
  deck->select(Garage, Mode::Full);
  if (!capture("full-light", 1280)) {
    return false;
  }
  appearance().dark = true;
  const auto before = capture("full-dark", 1280);
  // 顶栏和底栏的空白处也不能转动视角。
  drag(920, 50, 1320);
  drag(855, 1360, 1255);
  const auto still = capture("full-bars", 1280);
  if (!before || !still || scene_pixels(*before) != scene_pixels(*still) || deck->menu.get()) {
    return false;
  }
  drag(1280, 620, 1620);
  const auto after = capture("full-orbit", 1280);
  if (!after || scene_pixels(*before) == scene_pixels(*after)) {
    return false;
  }
  if (!std::getenv("DEEPAL_SR_UNAVAILABLE")) {
    for (const int row : { 10, 1430 }) {
      const auto offset = row * before->width() * 4;
      const auto size = before->width() * 4;
      if (
        std::ranges::equal(
          before->pixels().subspan(offset, size), after->pixels().subspan(offset, size)
        )
      ) {
        return false;
      }
    }
  }
  deck->select(Garage, Mode::Triple);
  return capture("restored", 404) != nullptr;
}

/**
 * 通过顶栏触发电量面板，覆盖正常和缺失读数。
 * @param directory 验收截图目录
 * @return 面板是否按预期打开并可截图
 */
bool check_energy(const std::filesystem::path &directory) {
  auto root = std::make_unique<ui::Widget>(nullptr);
  ui::dsl::Layers()(
    ui::dsl::Component<StatusBar>().height(94).valignment(ui::layout::VerticalAlignment::Top),
    ui::dsl::Component<ControlSheets>().center().visible(shell().modal)
  )
    .mount(root.get());
  ui::WindowBase host(std::move(root));
  host.on_focus_changed(true);
  host.on_resize(2560, 1440);
  appearance().dark = false;
  ui::advance(host);
  if (!ui::capture(host, 0xffe5ebf3)) {
    return false;
  }
  host.on_pointer_enter(452, 45);
  host.on_pointer_button(ui::MouseButton::Left, true, 452, 45);
  host.on_pointer_button(ui::MouseButton::Left, false, 452, 45);
  if (!shell().modal.get() || shell().sheet.get() != Sheet::Energy) {
    return false;
  }
  for (const bool dark : { false, true }) {
    appearance().dark = dark;
    if (dark) {
      vehicle().battery = -1;
      vehicle().range_km = -1;
      vehicle().charge_km = -1.f;
      vehicle().charge_consumption = -1000.f;
    }
    ui::advance(host);
    const auto image = ui::capture(host, dark ? 0xff121720 : 0xffe5ebf3);
    if (
      !image
      || !image->save_png((directory / (dark ? "energy-dark.png" : "energy-light.png")).string())
    ) {
      return false;
    }
  }
  return true;
}

} // namespace deepal::tests

export namespace deepal::tests {

/**
 * 模拟显示信号和一段长停顿，验证限频、变频和跳过过期帧。
 * @return 每个刷新周期最多消费一次，恢复时不会追赶已经错过的帧
 */
bool has_valid_cadence() {
  SrCadence cadence;
  constexpr std::int64_t kTick = 16'666'667;
  for (int i = 0; i < 120; ++i) {
    if (cadence.due(i * kTick, 30) != (i % 2 == 0)) {
      return false;
    }
  }
  return cadence.due(211 * kTick, 30) && !cadence.due(212 * kTick, 30)
         && cadence.due(213 * kTick, 60) && cadence.due(214 * kTick, 60)
         && cadence.due(215 * kTick, 10) && !cadence.due(220 * kTick, 10)
         && cadence.due(221 * kTick, 10) && cadence.due(222 * kTick, 5)
         && !cadence.due(233 * kTick, 5) && cadence.due(234 * kTick, 5);
}

/**
 * 检查重复采样、仪表信号、道路和视口分别触发的失效范围。
 * @return 只在全部三维输入不变时复用上一帧
 */
bool has_valid_scene_cache() {
  sr::SceneRenderer renderer("resources/sr");
  sr::SceneFrame data;
  data.markings.push_back({ .points = { { 2, 0, 1 }, { 2, 0, -10 } } });
  yuri::graphics::scene::Camera camera;
  const auto draw = [&] {
    return renderer.make(data, camera, 744, 1184, .033f);
  };
  const auto first = draw();
  ++data.sequence;
  data.received_us += 100000;
  if (!renderer.unchanged(data) || first != draw() || first->groups.empty()) {
    return false;
  }
  data.limit_kmh = 40;
  if (renderer.unchanged(data) || draw() != first || !renderer.unchanged(data)) {
    return false;
  }
  data.ego.left = true;
  const auto lit = draw();
  if (lit == first || lit->groups.front().mesh != first->groups.front().mesh) {
    return false;
  }
  camera.eye.x += 1.f;
  const auto rotated = draw();
  if (rotated == lit || rotated->groups.front().mesh != lit->groups.front().mesh) {
    return false;
  }
  data.markings.front().points.back().x += .1f;
  const auto changed = draw();
  if (changed->groups.front().mesh == rotated->groups.front().mesh) {
    return false;
  }
  data.night = true;
  const auto night = draw();
  if (night->groups.front().mesh == changed->groups.front().mesh) {
    return false;
  }
  data.targets.push_back(
    { .id = 1, .kind = sr::Kind::Sedan, .position = sr::Point { 0, 0, -4 }, .yaw = 0 }
  );
  const auto tracking = draw();
  data.targets.push_back(
    { .id = 2, .kind = sr::Kind::Sedan, .position = sr::Point { 100, 0, -4 }, .yaw = 0 }
  );
  if (!renderer.unchanged(data) || draw() != tracking || renderer.visibility.culled != 1) {
    return false;
  }
  data.targets.back().position->x = 90;
  if (!renderer.unchanged(data) || draw() != tracking) {
    return false;
  }
  data.targets.back().position->x = 2;
  if (renderer.unchanged(data) || draw() == tracking || renderer.visibility.drawn != 2) {
    return false;
  }
  data.targets.back().position->x = 90;
  if (renderer.unchanged(data) || draw() == tracking || renderer.visibility.drawn != 1) {
    return false;
  }
  data.targets.clear();
  const auto expired = draw();
  return tracking != night && expired != tracking && expired == draw()
         && renderer.make(data, camera, 960, 1184, .033f) != expired;
}

/** 道路和半透明轨迹的精简上传依赖固定的索引顺序及不使用法线、贴图的材质。 */
bool has_valid_road_quads() {
  namespace sc = yuri::graphics::scene;
  sr::SceneFrame data;
  data.markings.push_back({ .kind = sr::Mark::dashed, .points = { { 2, 0, 1 }, { 2, 0, -18 } } });
  data.markings.push_back({ .kind = sr::Mark::path, .points = { { 0, 0, 0 }, { 1, 0, -8 } } });
  sc::Frame frame;
  sr::draw_road(frame, data, false);
  bool solid = false, path = false;
  for (const auto &group : frame.groups) {
    const auto &mesh = *group.mesh;
    if (
      !mesh.flat_quads || mesh.base_color || mesh.vertices.empty() || mesh.vertices.size() % 4
      || mesh.indices.size() != mesh.vertices.size() / 4 * 6
    ) {
      return false;
    }
    solid |= !mesh.transparent;
    path |= mesh.transparent;
    for (std::uint32_t k = 0; k < mesh.vertices.size(); k += 4) {
      const auto mode = mesh.vertices[k].surface.w;
      if (mode != sc::shading::unlit && mode != sc::shading::ground) {
        return false;
      }
      for (unsigned i = 1; i < 4; ++i) {
        if (mesh.vertices[k + i].surface.w != mode) {
          return false;
        }
      }
      const std::array expected { k, k + 1, k + 2, k, k + 2, k + 3 };
      if (!std::ranges::equal(expected, std::span(mesh.indices).subspan(k / 4 * 6, 6))) {
        return false;
      }
    }
  }
  return solid && path;
}

/**
 * 在真实控件树中沿用同一个车辆卡片，检查变宽、手势和仪表显隐，保存日夜截图。
 * @param directory 本地验收输出目录
 * @return 成功为零
 */
int check_sr(const std::filesystem::path &directory) {
  if (!has_valid_cadence() || !has_valid_scene_cache()) {
    return 19;
  }
  if (!has_valid_timeline() || !has_valid_framing()) {
    return 1;
  }
  if (!has_valid_vehicles()) {
    return 12;
  }
  if (!has_valid_boundaries() || !has_valid_road_quads()) {
    return 16;
  }
  if (!has_valid_speed_limits()) {
    return 18;
  }
  std::filesystem::create_directories(directory);
  appearance().reduce_motion = true;
  ui::WindowBase host(std::make_unique<Vehicle>(nullptr));
  host.on_focus_changed(true);
  constexpr auto left = ui::MouseButton::Left;
  // 等灯机位下按原厂轿车外廓量取的 3 米投影基线，单位为像素。
  constexpr std::pair<int, float> kWaitingGaps[] {
    { 744, 125 }, { 960, 121 }, { 1648, 115 }, { 1728, 112 }, { 2560, 105 }
  };
  for (const auto &[width, expected_gap] : kWaitingGaps) {
    const auto gap = waiting_gap(width);
    std::cout << width << " px, 3 m gap " << gap << " px\n";
    if (!std::isfinite(gap) || std::abs(gap - expected_gap) > 2.f) {
      return 13;
    }
    host.on_resize(width, 1184);
    const auto cx = width * .5f;
    for (const bool dark : { false, true }) {
      appearance().dark = dark;
      const auto capture = [&](const std::string_view name) {
        ui::advance(host);
        auto image = ui::capture(host, 0xff151a28);
        const auto path =
          directory / std::format("{}-{}-{}.png", width, dark ? "dark" : "light", name);
        if (!image || !image->save_png(path.string())) {
          throw std::runtime_error(path.string());
        }
        return image;
      };
      drive_assist().smart_mode = 0;
      drive_assist().smart_tone = 0;
      drive_assist().cruise_kph = 75;
      drive_assist().speed_limit_kph = -1;
      const auto normal = capture("default");
      const auto pixels = scene_pixels(*normal);
      if (std::ranges::max(pixels) < 128) {
        return 2;
      }
      // 模拟仪表 30 覆盖场景的 80，或在感知完全断开时独立显示。取消后不能回填 80。
      drive_assist().speed_limit_kph = 30;
      const auto sign = capture("limit");
      const auto limit = ring_pixels(*sign, -180);
      drive_assist().speed_limit_kph = 0;
      const auto hidden = ring_pixels(*capture("no-limit"), -180);
      const auto fallback = ring_pixels(*normal, -180);
      const bool offline = std::getenv("DEEPAL_SR_UNAVAILABLE") != nullptr;
      if (
        limit == hidden || limit == fallback || (fallback == hidden) != offline
        || !has_red_ring(*sign, width / 2 - 180, 144)
        || has_red_ring(*normal, width / 2 - 180, 144) == offline
      ) {
        return 11;
      }
      drive_assist().speed_limit_kph = -1;
      drive_assist().smart_mode = 3;
      drive_assist().smart_tone = 1;
      const auto assist = capture("assist");
      if (
        ring_pixels(*normal, 180) == ring_pixels(*assist, 180)
        || has_red_ring(*assist, width / 2 + 180, 144)
      ) {
        return 3;
      }
      drive_assist().cruise_kph = -1;
      if (ring_pixels(*normal, 180) != ring_pixels(*capture("invalid"), 180)) {
        return 4;
      }
      vehicle().gear = Gear::Drive;
      vehicle().speed_kph = 48;
      const auto driving = scene_pixels(*capture("drive"));
      if (driving == pixels) {
        return 9;
      }
      vehicle().speed_kph = 120;
      drive_assist().cruise_kph = 125;
      capture("highway");
      appearance().text_scale = 1.2f;
      capture("large-text");
      appearance().text_scale = 1.f;
      vehicle().speed_kph = 0;
      drive_assist().smart_tone = 0;
      vehicle().brake = 1;
      capture("stopping");
      // 无感知时没有红灯信号，连续制动一秒后仍应切至等灯机位。
      std::this_thread::sleep_for(std::chrono::milliseconds(offline ? 1020 : 520));
      const auto waiting = scene_pixels(*capture("wait"));
      if (waiting == pixels || waiting == driving) {
        return 10;
      }
      vehicle().brake = 0;
      vehicle().gear = Gear::Park;
      const auto parked = capture("park");
      if (width == 744) {
        // 只切换仪表信号，逐帧比对车身两侧，首拍和下一拍都必须立即响应。
        const auto check_turn = [&](const int lhs, const int rhs, const std::string_view name) {
          vehicle().turn_left = lhs;
          vehicle().turn_right = rhs;
          const auto image = capture(name);
          std::array<bool, 2> changed {};
          for (int y = 540; y < 1080; ++y) {
            for (int side = 0; side < 2; ++side) {
              const int x = width / 2 + (side - 1) * 120;
              const auto offset = 4 * (y * width + x);
              changed[side] |= !std::ranges::equal(
                parked->pixels().subspan(offset, 4 * 120), image->pixels().subspan(offset, 4 * 120)
              );
            }
          }
          return changed[0] == (lhs == 1) && changed[1] == (rhs == 1);
        };
        if (
          !check_turn(1, 0, "turn-left") || !check_turn(0, 0, "turn-off")
          || !check_turn(1, 0, "turn-repeat") || !check_turn(1, 1, "turn-both")
          || !check_turn(0, 1, "turn-right") || !check_turn(-1, -1, "turn-unknown")
        ) {
          return 15;
        }
        vehicle().turn_left = 0;
        vehicle().turn_right = 0;
      }

      host.on_pointer_enter(cx, 480);
      host.on_pointer_button(left, true, cx, 480);
      if (width == 744 && !dark && !offline) {
        // 横向转到车身侧面，保持按下状态继续向下拖过 74 度。
        for (const int dy : { 0, 12, 80, 170 }) {
          host.on_pointer_motion(cx - 242, 480 + dy);
          capture(std::format("side-{}", dy));
        }
      }
      host.on_pointer_motion(cx + 128, 318);
      host.on_pointer_button(left, false, cx + 128, 318);
      const auto drag = scene_pixels(*capture("drag"));
      if (drag == pixels) {
        return 5;
      }
      host.on_pointer_axis(cx, 480, 0, 1);
      if (scene_pixels(*capture("zoom")) == drag) {
        return 6;
      }
      for (int i = 0; i < 2; ++i) {
        host.on_pointer_button(left, true, cx, 480);
        host.on_pointer_button(left, false, cx, 480);
      }
      if (scene_pixels(*capture("reset")) != pixels) {
        return 7;
      }
      host.on_pointer_leave();
    }
    const auto peak = std::max(max_drag_step(width, false), max_drag_step(width, true));
    std::cout << width << " px, max drag step " << peak << " px\n";
    if (!(peak > 0 && peak <= 2.f)) {
      return 14;
    }
    std::cout << width << " px PASS\n";
  }
  if (!check_sr_layout(directory)) {
    return 17;
  }
  std::cout << "SR layout PASS\n";
  if (!check_energy(directory)) {
    return 8;
  }
  std::cout << "energy PASS\n";
  return 0;
}

} // namespace deepal::tests
