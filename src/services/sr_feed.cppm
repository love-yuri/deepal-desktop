module;
#ifdef __ANDROID__
#include <android/log.h>
#include <sys/system_properties.h>
#endif

export module deepal.services.sr_feed;

import std;
import deepal.services.sr_frame;
import deepal.services.sr_timeline;
import deepal.services.sr_data_source;
import deepal.services.sr_dds_reader;
import deepal.services.sr_dds_decoder;
#ifdef _WIN32
import deepal.services.sr_preview;
#endif

export namespace deepal {

/** 一帧可用的感知数据。零目标的有效帧和主流超时必须分开。 */
struct SrSample {
  sr::SceneFrame frame;   // 彼此独立过期的场景图层
  bool available = false; // 目标流在最近一秒内收到有效帧
};

/** 随车辆卡片按需唤醒。只读线程负责厂商库、解码和去重，界面只采样。 */
class SrFeed {
public:
  /** 停止接收并等待读取端释放自己的订阅和主题。 */
  ~SrFeed();

  /**
   * 在界面线程取得当前帧，同时续期订阅。
   * @param now 本机单调微秒
   * @return 未就绪或数据过期时不补画目标
   */
  SrSample sample(sr::Time now);

private:
#ifdef __ANDROID__
  /** 等待可见请求，在读端初始化失败后延迟重试。 */
  void run();

  /**
   * 使用车辆自带配置建立只读订阅。
   * @throws std::runtime_error 配置或读取端不可用
   */
  void listen();

  std::mutex mutex_;                              // 保护时间线和休眠条件
  std::condition_variable wake_;                  // 窗口再次显示或销毁时唤醒
  sr::Timeline timeline_ { sr::Stream::objects }; // 对齐各流到达时间
  std::atomic<sr::Time> until_ { 0 };             // 不再绘制后释放车端订阅
  std::atomic<bool> stopping_ { false };          // 关闭工作线程
  std::thread worker_;                            // 首次绘制时才创建
#endif
};

} // namespace deepal

namespace deepal {

SrFeed::~SrFeed() {
#ifdef __ANDROID__
  if (worker_.joinable()) {
    {
      std::lock_guard lock(mutex_);
      stopping_ = true;
    }
    wake_.notify_one();
    worker_.join();
  }
#endif
}

SrSample SrFeed::sample(const sr::Time now) {
#ifdef _WIN32
  // 只有 Windows 离屏验收和开发预览编译了此夹具。
  if (std::getenv("DEEPAL_SR_UNAVAILABLE")) {
    return {};
  }
  return { sr::queue_scene(now), true };
#elif defined(__ANDROID__)
  std::lock_guard lock(mutex_);
  const auto expired = until_.exchange(now + 2000000) <= now;
  if (!worker_.joinable()) {
    worker_ = std::thread([this] {
      run();
    });
  } else if (expired) {
    wake_.notify_one();
  }
  return { timeline_.sample(now), timeline_.state(now) == sr::Connection::running };
#else
  return {};
#endif
}

#ifdef __ANDROID__
void SrFeed::run() {
  while (!stopping_) {
    std::unique_lock lock(mutex_);
    wake_.wait(lock, [this] {
      return stopping_ || sr::now_us() < until_;
    });
    if (stopping_) {
      return;
    }
    lock.unlock();
    try {
      listen();
    } catch (const std::exception &error) {
      __android_log_print(ANDROID_LOG_WARN, "DesktopSR", "订阅不可用，稍后重试：%s", error.what());
      lock.lock();
      wake_.wait_for(lock, std::chrono::seconds(5), [this] {
        return stopping_.load();
      });
    }
  }
}

void SrFeed::listen() {
  std::ifstream file(sr::dds::config_path, std::ios::binary | std::ios::ate);
  const auto size = file.tellg();
  if (size <= 0 || size > (1 << 20)) {
    throw std::runtime_error("车辆 DDS 配置不可用");
  }
  std::string xml(static_cast<std::size_t>(size), '\0');
  file.seekg(0);
  if (!file.read(xml.data(), size) || xml.contains('\0') || !xml.contains('<')) {
    throw std::runtime_error("车辆 DDS 配置无效");
  }

  // 与 Android 车况服务的 Build.MODEL 判定一致，读取失败时不启用限速补显。
  std::array<char, PROP_VALUE_MAX> model {};
  __system_property_get("ro.product.model", model.data());
  const auto calibration = sr::calibration_for_model(model.data());
  sr::dds::Reader reader;
  reader.open(xml);
  std::array<sr::Bytes, 4> last;
  std::array<std::optional<sr::Time>, 4> stamps;
  std::array<bool, 4> warned {};
  while (!stopping_ && sr::now_us() < until_) {
    bool received = false;
    for (unsigned i = 0; i < last.size(); ++i) {
      sr::Packet packet;
      if (!reader.take(i, packet)) {
        continue;
      }
      received = true;
      try {
        auto data = sr::decode(packet, calibration);
        auto &bytes = std::get<sr::Bytes>(packet.body);
        const auto stamp = data.frame.measured_us;
        if (stamp && stamps[i] == stamp && bytes == last[i]) {
          continue;
        }
        bool accepted;
        {
          std::lock_guard lock(mutex_);
          accepted = timeline_.push(packet.stream, std::move(data.frame));
        }
        if (accepted) {
          stamps[i] = stamp;
          last[i] = std::move(bytes);
          warned[i] = false;
        }
      } catch (const std::exception &error) {
        // 坏包不能重置其它主题或刷新已过期数据的时间戳。
        if (!std::exchange(warned[i], true)) {
          __android_log_print(
            ANDROID_LOG_WARN, "DesktopSR", "丢弃主题 %u 的无效数据：%s", i, error.what()
          );
        }
      }
    }
    if (!received) {
      std::this_thread::sleep_for(std::chrono::milliseconds(5));
    }
  }
}
#endif

} // namespace deepal
