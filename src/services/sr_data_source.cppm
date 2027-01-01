// 传输与呈现的分界。Packet 保存到达顺序与原始字节，SceneFrame 是解码后的业务视图。
export module deepal.services.sr_data_source;

import std;
import deepal.services.sr_frame;

export namespace deepal::sr {

enum class Stream : std::uint8_t { scene, objects, road, lights, tips, vehicle, count };
enum class Encoding : std::uint8_t { normalized, cdr, protobuf };

struct Endpoint {
  std::string_view topic, type;
};

// 仅列接入的已核对目标、道路、主灯和提示通知，不启动任何 RPC 代理。
constexpr std::array<Endpoint, static_cast<std::size_t>(Stream::count)> endpoints {
  { { "SceneFrame", "sr::SceneFrame" },
    { "hmi_interface____HmiInterface__BasicObjfusion32", "carDrive::Basc_Objfusion32_Ntf" },
    { "hmi_interface____HmiInterface__BasicMapRoadScene", "carDrive::Basic_RoadScene_Ntf" },
    { "hmi_interface____HmiInterface__BasicTrafficLightScene",
      "carDrive::Basic_TrafficLightScene_Ntf" },
    { "hmi_interface____HmiInterface__BasicSmartDrivingTips",
      "carDrive::Basic_SmartDrivingTips_Ntf" },
    { "VehicleLightService", "sr::Ego" } }
};

using Bytes = std::vector<std::uint8_t>;

struct Packet {
  Stream stream = Stream::scene;
  Encoding encoding = Encoding::normalized;
  Time arrival = 0; // 单调时钟微秒
  std::optional<std::int64_t> dds_timestamp_ns;
  std::variant<SceneFrame, Bytes> body;
};

} // namespace deepal::sr
