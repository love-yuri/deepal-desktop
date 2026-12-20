// Android 媒体会话缓存：Kotlin 后台线程读取正在播放的歌曲并经 JNI 写入，界面线程只读取快照。

module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.media_data;

import std;

export namespace deepal {

/** 当前播放来源快照。文本读不到时为空串，时长未知时为 -1。 */
struct MediaData {
  int permission = -1;                                  // 1 已授权读取，0 未授权，-1 尚未查询
  bool available = false;                               // 是否有可展示的播放会话
  bool playing = false;                                 // 是否在播放、缓冲或连接中
  std::string title;                                    // 歌曲标题
  std::string artist;                                   // 歌手
  std::string album;                                    // 专辑
  std::string app_name;                                 // 播放应用名称
  std::string package_name;                             // 播放应用包名
  std::int64_t duration_ms = -1;                        // 总时长，ms，-1 未知
  std::int64_t position_ms = 0;                         // 发布时的已播放位置，ms
  float speed = 0.f;                                    // 播放速度
  std::uint64_t actions = 0;                            // PlaybackState.ACTION_* 掩码
  int rating_heart = -1;                                // 1 已收藏，0 未收藏，-1 未知
  std::chrono::steady_clock::time_point at {};          // 最近一次发布时刻
  std::string artwork_key;                              // 封面缓存键
  std::shared_ptr<const std::string> artwork;           // 封面或应用图标的编码字节
};

/** 媒体来源。界面线程读取缓存，不做任何阻塞的 Binder 调用。 */
class MediaSource {
public:
  /** 返回最近一次发布的快照。 */
  MediaData snapshot() const;
};

} // namespace deepal

namespace deepal {

#ifdef __ANDROID__
std::mutex media_mutex; // 保护后台线程写入与界面线程读取
MediaData media_cache;  // 最近一次发布，未收到数据时全部缺省

/**
 * 将 JVM 字符串复制为标准 UTF-8。
 * @param env JNI 环境
 * @param value 待复制的字符串，可为空
 */
std::string media_string(JNIEnv *env, const jstring value) {
  if (value == nullptr) return {};
  const auto *const chars = env->GetStringUTFChars(value, nullptr);
  if (chars == nullptr) return {};
  std::string result(chars);
  env->ReleaseStringUTFChars(value, chars);
  return result;
}

/**
 * Kotlin 后台线程发布当前媒体会话。
 * @param permission 1 已授权读取，0 未授权，-1 尚未查询
 * @param available 是否有可展示的播放会话
 * @param title 歌曲标题
 * @param artist 歌手
 * @param album 专辑
 * @param app_name 播放应用名称
 * @param package_name 播放应用包名
 * @param playing 是否在播放、缓冲或连接中
 * @param duration_ms 总时长，ms，0 表示未知
 * @param position_ms 发布时的已播放位置，ms
 * @param speed 播放速度
 * @param actions PlaybackState.ACTION_* 掩码
 * @param rating_heart 1 已收藏，0 未收藏，-1 未知
 * @param artwork_key 封面缓存键
 * @param artwork 封面或应用图标的编码字节
 */
extern "C" JNIEXPORT void JNICALL Java_dev_deepal_desktop_AndroidMedia_publish(
  JNIEnv *env, jobject, const jint permission, const jboolean available, jstring title, jstring artist,
  jstring album, jstring app_name, jstring package_name, const jboolean playing, const jlong duration_ms,
  const jlong position_ms, const jfloat speed, const jlong actions, const jint rating_heart,
  jstring artwork_key, jbyteArray artwork
) {
  MediaData next;
  next.permission = permission;
  next.available = available == JNI_TRUE;
  next.title = media_string(env, title);
  next.artist = media_string(env, artist);
  next.album = media_string(env, album);
  next.app_name = media_string(env, app_name);
  next.package_name = media_string(env, package_name);
  next.playing = playing == JNI_TRUE;
  next.duration_ms = duration_ms > 0 ? duration_ms : -1;
  next.position_ms = std::max<std::int64_t>(0, position_ms);
  next.speed = speed;
  next.actions = static_cast<std::uint64_t>(actions);
  next.rating_heart = rating_heart;
  next.artwork_key = media_string(env, artwork_key);
  if (artwork != nullptr) {
    const auto length = env->GetArrayLength(artwork);
    if (length > 0) {
      auto bytes = std::make_shared<std::string>(static_cast<std::size_t>(length), '\0');
      env->GetByteArrayRegion(artwork, 0, length, reinterpret_cast<jbyte *>(bytes->data()));
      if (env->ExceptionCheck()) {
        env->ExceptionClear();
      } else {
        next.artwork = std::move(bytes);
      }
    }
  }
  next.at = std::chrono::steady_clock::now();
  const std::lock_guard lock {media_mutex};
  media_cache = std::move(next);
}
#endif

MediaData MediaSource::snapshot() const {
#ifdef __ANDROID__
  const std::lock_guard lock {media_mutex};
  return media_cache;
#else
  return {};
#endif
}

} // namespace deepal
