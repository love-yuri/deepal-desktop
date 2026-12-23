// 媒体会话服务：系统正在播放的歌曲和传输能力，每项状态一个 Property。
// Android 由平台把一次会话快照编成一条消息上报，经 native_bridge 在同一次 UI 任务里写入，
// 界面不会看到歌名和封面各来自不同歌曲的组合。

export module deepal.services.media;

import std;
import yuri.core;
import yuri.graphics.types;
import yuri.ui;

export namespace deepal {

using yuri::graphics::ImagePtr;
using yuri::ui::Property;

using MediaClock = std::chrono::steady_clock;

/** 一次会话快照。文本读不到时为空串，时长未知时为 -1。 */
struct MediaSession {
  int permission = -1;                       // 1 已授权读取，0 未授权，-1 尚未查询
  bool available = false;                    // 是否有可展示的播放会话
  bool playing = false;                      // 是否在播放、缓冲或连接中
  std::string title;                         // 歌曲标题
  std::string artist;                        // 歌手
  std::string album;                         // 专辑
  std::string app_name;                      // 播放应用名称
  std::string package_name;                  // 播放应用包名
  std::int64_t duration_ms = -1;             // 总时长，ms
  std::int64_t position_ms = 0;              // 快照时刻的已播放位置，ms
  float speed = 0.f;                         // 播放速度
  std::uint64_t actions = 0;                 // PlaybackState.ACTION_* 掩码
  int rating_heart = -1;                     // 1 已收藏，0 未收藏，-1 未知
  std::string artwork_key;                   // 封面缓存键
};

/** 媒体会话服务。所有属性在 UI 线程读写。 */
class MediaService {
public:
  Property<int> permission { -1 };
  Property<bool> available { false };
  Property<bool> playing { false };
  Property<std::string> title;
  Property<std::string> artist;
  Property<std::string> album;
  Property<std::string> app_name;
  Property<std::string> package_name;
  Property<std::int64_t> duration_ms { -1 };
  Property<std::int64_t> position_ms { 0 };
  Property<float> speed { 0.f };
  Property<std::uint64_t> actions { 0 };
  Property<int> rating_heart { -1 };
  Property<std::string> artwork_key;         // 当前快照要求的封面键
  Property<ImagePtr> artwork;                // 已解码的封面或应用图标，没有时为空

  /** position_ms 的采样时刻；推进进度条时按播放速度补偿经过的时间。 */
  [[nodiscard]] MediaClock::time_point position_at() const noexcept {
    return position_at_;
  }

  /** 平台上报一次会话快照。 */
  void publish_session(const MediaSession &session);

  /**
   * 平台上报已解码的封面。
   * @param key 封面键，与当前快照的 artwork_key 不一致时丢弃，避免显示上一首的图
   * @param image 解码结果，空指针表示没有封面
   */
  void publish_artwork(const std::string &key, ImagePtr image);

private:
  MediaClock::time_point position_at_ {};    // position_ms 的采样时刻
};

MediaService &media();

} // namespace deepal

namespace deepal {

void MediaService::publish_session(const MediaSession &session) {
  // 换歌后旧封面不再对应当前歌曲，先清掉，等新封面到达再显示。
  if (session.artwork_key != artwork_key.get()) {
    artwork = nullptr;
  }
  permission = session.permission;
  available = session.available;
  playing = session.playing;
  title = session.title;
  artist = session.artist;
  album = session.album;
  app_name = session.app_name;
  package_name = session.package_name;
  duration_ms = session.duration_ms;
  position_ms = session.position_ms;
  speed = session.speed;
  actions = session.actions;
  rating_heart = session.rating_heart;
  artwork_key = session.artwork_key;
  position_at_ = MediaClock::now();
}

void MediaService::publish_artwork(const std::string &key, ImagePtr image) {
  if (key != artwork_key.get()) {
    return;
  }
  artwork = std::move(image);
}

MediaService &media() {
  return *yuri::injector->get_required_service<MediaService>();
}

} // namespace deepal
