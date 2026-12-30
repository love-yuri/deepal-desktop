module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.views.music;

import std;
import yuri.ui;
import yuri.core;
import yuri.graphics;
import deepal.controls;
import deepal.vehicle_control.vehicle_state;
import deepal.services.media;
import deepal.app.shell_state;
#ifdef __ANDROID__
import deepal.app.platform;
import deepal.app.scheduler;
#endif

export namespace deepal {

/** 音乐面板：Windows 使用本地演示曲库，Android 读取系统媒体会话中正在播放的歌曲。 */
class Music : public yuri::ui::Widget {
public:
  /**
   * 创建音乐面板并挂载界面。
   * @param parent 父控件
   */
  explicit Music(Widget *parent);

  /** 推进播放进度、读取 Android 媒体会话，由宿主每秒调用。 */
  void tick();

  /** 打开播放队列浮层；Android 改为唤起系统音乐应用。 */
  void show_queue();

  /** 布置背景、头部、封面、信息区和播放控制。 */
  void layout_children() override;

private:
#ifdef __ANDROID__
  /** 将系统媒体会话快照同步到界面属性。 */
  void sync_media();
#else
  /** 单首歌曲的静态信息。 */
  struct Song {
    std::string title;       // 歌曲标题
    std::string artist;      // 歌手名
    std::string cover;       // 封面资源名
    int duration_seconds {}; // 总时长，单位秒
  };

  /** 随交互整体写入的播放状态。 */
  struct Player {
    std::size_t current = 0;          // 当前歌曲下标
    bool playing = true;              // 是否正在播放
    bool shuffle = false;             // 是否随机播放
    std::vector<unsigned char> liked; // 各歌曲是否已收藏

    /** 比较播放状态。 */
    bool operator==(const Player &) const = default;
  };

  /** 创建播放队列浮层。 */
  void build_queue();

  yuri::ui::components::ViewBox *queue_box_ = nullptr; // 队列浮层的设计尺寸容器

  /**
   * 发出提示文字。
   * @param text 提示内容
   */
  void toast(std::string text) const;

  /**
   * 切换到指定歌曲并从头播放。
   * @param index 目标歌曲下标
   */
  void select_song(std::size_t index);

  /** 关闭播放队列浮层。 */
  void close_queue();

  /**
   * 修改播放状态并通知界面。
   * @tparam Change 修改函数类型
   * @param change 接收可写播放状态的函数
   */
  template <typename Change>
  void edit_player(Change &&change);

  /**
   * 创建播放队列中的一行。
   * @param song 歌曲信息
   * @param index 队列下标
   * @return 行节点的创建函数
   */
  [[nodiscard]] yuri::ui::dsl::Create make_queue_row(const Song &song, std::size_t index);

  const std::vector<Song> songs_;                      // 模拟曲库
  yuri::ui::Property<Player> player_;                  // 播放状态
  std::chrono::steady_clock::time_point origin_ {};    // 播放计时起点
  bool has_origin_ = false;                            // 是否已建立计时起点
#endif

  /** 创建背景、头部、封面、信息区和传输行。 */
  void build();

  /** 切换当前歌曲的收藏状态。 */
  void toggle_favorite();

  /** 切换列表循环与随机播放；Android 没有对应会话能力，不提供该入口。 */
  void toggle_shuffle();

  /** 切换播放与暂停。 */
  void toggle_play();

  /** 切换到下一首。 */
  void next_song();

  /** 进度回到开头，已不足三秒时切换到上一首。 */
  void previous_song();

  /**
   * 按进度比例跳转播放位置。
   * @param progress 0 到 1 的进度比例
   */
  void seek(float progress);

  /**
   * 写入已播放秒数并同步进度比例。
   * @param seconds 已播放秒数
   */
  void set_elapsed(int seconds);

  yuri::ui::Property<std::string> title_;              // 当前歌曲标题
  yuri::ui::Property<std::string> artist_;             // 当前歌手
  yuri::ui::Property<std::string> app_name_ { "音乐" }; // 播放应用名称
  yuri::ui::Property<int> duration_seconds_ { -1 };    // 总时长，-1 表示未知
  yuri::ui::Property<yuri::graphics::ImagePtr> artwork_; // 当前封面
  yuri::ui::Property<bool> has_artwork_ { false };     // 是否有可用封面
  yuri::ui::Property<bool> playing_ { false };         // 是否正在播放
  yuri::ui::Property<bool> liked_ { false };           // 是否已收藏
  yuri::ui::Property<bool> favorite_supported_ { false }; // 当前来源是否支持收藏
  yuri::ui::Property<bool> shuffle_ { false };         // 是否随机播放
  yuri::ui::Property<bool> shuffle_supported_ { false }; // 是否显示播放模式入口
  yuri::ui::Property<bool> available_ { false };       // 是否有可展示的播放会话
  yuri::ui::Property<std::string> unavailable_text_;   // 不可用状态说明
  yuri::ui::Property<std::string> unavailable_action_; // 不可用状态按钮文字
  yuri::ui::Property<int> elapsed_;                    // 已播放秒数
  yuri::ui::Property<float> progress_;                 // 播放进度比例
  yuri::ui::Property<bool> queue_open_ { false };      // 播放队列浮层是否打开
  yuri::ui::Property<bool> wide_ { false };            // 是否使用宽布局
  yuri::ui::Widget *background_ = nullptr;             // 渐变背景
  yuri::ui::Widget *header_ = nullptr;                 // 应用名与收藏行
  yuri::ui::Widget *cover_shadow_ = nullptr;           // 封面投影
  yuri::ui::Widget *cover_ = nullptr;                  // 当前封面或占位图
  yuri::ui::Widget *info_ = nullptr;                   // 歌名、歌手与进度
  yuri::ui::Widget *transport_ = nullptr;              // 传输按钮行
  yuri::ui::Widget *unavailable_ = nullptr;            // 不可用状态
  std::chrono::steady_clock::time_point seek_hold_ {};  // 拖动进度后暂停推进的截止时刻
#ifdef __ANDROID__
  int media_permission_ = -1;                          // 1 已授权读取，0 未授权，-1 尚未查询
#endif
};

} // namespace deepal

namespace deepal {

using namespace yuri::ui;
namespace dsl = yuri::ui::dsl;
using yuri::ui::layout::Alignment;
using yuri::ui::layout::HorizontalAlignment;
using yuri::ui::layout::Insets;
using yuri::ui::layout::VerticalAlignment;

constexpr std::uint32_t kLabelDay = 0xff171834u;         // 日间主文字色
constexpr std::uint32_t kLabelNight = 0xfff4f7ffu;       // 夜间主文字色
constexpr std::uint32_t kLabel2Day = 0xff475364u;        // 日间次文字色
constexpr std::uint32_t kLabel2Night = 0xffc6d1dfu;      // 夜间次文字色
constexpr std::uint32_t kPanelTopDay = 0xffd6e4dfu;      // 日间面板渐变上端
constexpr std::uint32_t kPanelBottomDay = 0xfff4f6efu;   // 日间面板渐变下端
constexpr std::uint32_t kPanelTopNight = 0xff334943u;    // 夜间面板渐变上端
constexpr std::uint32_t kPanelBottomNight = 0xff22282cu; // 夜间面板渐变下端
constexpr std::uint32_t kFavoriteDay = 0xffdc3856u;      // 日间收藏色
constexpr std::uint32_t kFavoriteNight = 0xffff7187u;    // 夜间收藏色
constexpr std::uint32_t kOnPlayDay = 0xfff4f6efu;        // 日间播放按钮图标色
constexpr std::uint32_t kOnPlayNight = 0xff22282cu;      // 夜间播放按钮图标色
constexpr std::uint32_t kPlayBgDay = 0xff171834u;        // 日间播放按钮背景色
constexpr std::uint32_t kPlayBgNight = 0xfff4f7ffu;      // 夜间播放按钮背景色
constexpr std::uint64_t kActionSetRating = 128;          // Android PlaybackState.ACTION_SET_RATING

#ifdef __ANDROID__
constexpr int kMediaToggle = 0;    // 播放与暂停
constexpr int kMediaNext = 1;      // 下一首
constexpr int kMediaPrevious = 2;  // 上一首
constexpr int kMediaLike = 3;      // 收藏与取消收藏

/** 向当前系统播放会话发送传输控制命令；执行结果以会话回报为准。 */
void send_media_command(const int action) {
  jvalue arg {};
  arg.i = action;
  invoke_host("mediaCommand", "(I)Z", &arg);
}

/** 请求当前系统播放会话跳转到指定毫秒。 */
void send_media_seek(const std::int64_t position_ms) {
  jvalue arg {};
  arg.j = static_cast<jlong>(position_ms);
  invoke_host("mediaSeek", "(J)Z", &arg);
}
#else
constexpr int kStartSeconds = 86;        // 首曲初始播放秒数
constexpr int kStartDuration = 299;      // 首曲总时长，单位秒
constexpr int kSongCount = 4;            // 模拟曲库的歌曲数量
constexpr std::uint32_t kQueueBgDay = 0xf2ffffffu;       // 日间队列浮层背景色
constexpr std::uint32_t kQueueBgNight = 0xf2222428u;     // 夜间队列浮层背景色
constexpr std::uint32_t kQueueActiveDay = 0x1a2173edu;   // 日间队列当前项背景色
constexpr std::uint32_t kQueueActiveNight = 0x2a77baffu; // 夜间队列当前项背景色
constexpr std::uint32_t kOverlayDay = 0x660b1829u;       // 日间队列遮罩色
constexpr std::uint32_t kOverlayNight = 0x88000000u;     // 夜间队列遮罩色
#endif

/**
 * 格式化播放时间。
 * @param total_seconds 总秒数，负数表示未知
 * @return mm:ss 文本；未知时为 --:--
 */
[[nodiscard]] std::string format_time(const int total_seconds) {
  if (total_seconds < 0) return "--:--";
  const int clamped = std::max(0, total_seconds);
  return std::format("{:02}:{:02}", clamped / 60, clamped % 60);
}

#ifndef __ANDROID__
template <typename Change>
void Music::edit_player(Change &&change) {
  auto next = player_.get();
  std::invoke(std::forward<Change>(change), next);
  player_ = std::move(next);
}
#endif

Music::Music(yuri::ui::Widget *parent) :
  yuri::ui::Widget(parent)
#ifndef __ANDROID__
  ,
  songs_({
    Song { .title = "七里香", .artist = "周杰伦", .cover = "jasmine", .duration_seconds = 299 },
    Song { .title = "晴天", .artist = "周杰伦", .cover = "yeh", .duration_seconds = 269 },
    Song { .title = "搁浅", .artist = "周杰伦", .cover = "jasmine", .duration_seconds = 239 },
    Song { .title = "她的睫毛", .artist = "周杰伦", .cover = "yeh", .duration_seconds = 232 },
  }),
  player_(Player { .liked = std::vector<unsigned char>(kSongCount, 0) })
#endif
{
#ifdef __ANDROID__
  build();
  // 会话的任何一项变化都整块重新同步；值没有变化的属性不会触发。
  const auto watch = [this](auto &...props) {
    (bind(props, [this](const auto &) { sync_media(); }), ...);
  };
  auto &session = media();
  watch(session.permission, session.available, session.title, session.artist, session.app_name,
        session.duration_ms, session.playing, session.actions, session.rating_heart, session.artwork);
  sync_media();
#else
  available_ = true;
  favorite_supported_ = true;
  shuffle_supported_ = true;
  app_name_ = "QQ音乐";
  elapsed_ = kStartSeconds;
  progress_ = static_cast<float>(kStartSeconds) / static_cast<float>(kStartDuration);
  // 模拟曲库的当前歌曲与播放状态由 Player 统一驱动，界面只订阅派生属性。
  bind(player_, [this](const Player &player) {
    const auto &song = songs_[player.current];
    title_ = song.title;
    artist_ = song.artist;
    duration_seconds_ = song.duration_seconds;
    artwork_ = deepal::image(song.cover);
    has_artwork_ = true;
    playing_ = player.playing;
    liked_ = player.liked[player.current] != 0;
    shuffle_ = player.shuffle;
  });
  build();
#endif
}

void Music::build() {
  const auto total = duration_seconds_.map([](const int seconds) { return format_time(seconds); });
  const auto elapsed = elapsed_.map([](const int seconds) { return format_time(seconds); });

  background_ = dsl::mount_into(*this, deepal::gradient(kPanelTopDay, kPanelBottomDay, kPanelTopNight, kPanelBottomNight));

  // 头部：应用图标与名称靠左，收藏按钮靠右；Android 当前来源不支持收藏时隐藏。
  header_ = dsl::mount_into(*this, dsl::HBox(13.f)(
    deepal::icon("music", 46.f).margin(Insets(0.f, 2.f, 0.f, 0.f)).valignment(VerticalAlignment::Center),
    deepal::label(app_name_, 30.f, kLabelDay, kLabelNight, true).margin(Insets(0.f, 2.f, 0.f, 0.f)).align(Alignment::CenterLeft),
    dsl::VBox().flex(1.f),
    deepal::tap([this] { toggle_favorite(); },
      dsl::When(liked_).keep_alive().center()
        .then(deepal::icon("heartFilled", 40.f, kFavoriteDay, kFavoriteNight).center())
        .otherwise(deepal::icon("heart", 40.f, kLabelDay, kLabelNight).center()))
      .fixed_size(88.f, 88.f).visible(favorite_supported_)
  ).visible(available_));

  // 封面与投影由 layout_children 按面板尺寸定位，封面随当前歌曲切换。
  cover_shadow_ = dsl::mount_into(*this, dsl::Image().image(deepal::image("cover-shadow")).visible(available_));
#ifdef __ANDROID__
  // 没有专辑图时保留中性底和音乐图标，不冒充真实封面。
  cover_ = dsl::mount_into(*this, dsl::Layers().visible(available_)(
    dsl::Border().radius(32.f).background(tone(0xffdbe5f1, 0xff2a3544)),
    deepal::icon("music", 176.f).opacity(0.55f).center().visible(!has_artwork_),
    dsl::Image().radius(32.f).image(artwork_).visible(has_artwork_)
  ));
#else
  cover_ = dsl::mount_into(*this, dsl::Image().radius(32.f).image(artwork_).visible(available_));
#endif

  // 信息区：歌名与歌手按宽窄布局切换字号，进度条固定在底部，剩余空间由弹性空白吸收。
  info_ = dsl::mount_into(*this, dsl::VBox()(
    dsl::When(wide_).keep_alive().flex(0)
      .then(deepal::label(title_, 64.f, kLabelDay, kLabelNight, true).height(88.f))
      .otherwise(deepal::label(title_, 44.f, kLabelDay, kLabelNight, true).height(60.f)),
    dsl::When(wide_).keep_alive().flex(0)
      .then(deepal::label(artist_, 38.f, kLabel2Day, kLabel2Night).height(50.f).margin(Insets(0.f, -4.f, 0.f, 0.f)))
      .otherwise(deepal::label(artist_, 30.f, kLabel2Day, kLabel2Night).height(40.f).margin(Insets(0.f, 8.f, 0.f, 0.f))),
    dsl::VBox().flex(1.f),
    deepal::slider(progress_, [this](const float value) { seek(value); }).height(52.f).flex(0),
    dsl::HBox()(
      deepal::label(elapsed, 24.f, kLabel2Day, kLabel2Night).align(Alignment::CenterLeft),
      dsl::VBox().flex(1.f),
      deepal::label(total, 24.f, kLabel2Day, kLabel2Night).align(Alignment::CenterRight)).height(28.f).flex(0)
  ).visible(available_));

  // 传输行：两侧各占一格让上一首、播放、下一首始终居中，播放模式与队列按钮贴两端。
  // Android 不提供播放模式切换，左端保留同宽占位以维持按钮组居中。
  transport_ = dsl::mount_into(*this, dsl::HBox()(
    dsl::Layers()(
      deepal::tap([this] { toggle_shuffle(); },
        dsl::When(shuffle_).keep_alive().center()
          .then(deepal::icon("shuffle", 40.f, kLabelDay, kLabelNight).center())
          .otherwise(deepal::icon("repeat", 40.f, kLabelDay, kLabelNight).center()))
        .fixed_size(88.f, 88.f).visible(shuffle_supported_)
    ).fixed_size(88.f, 88.f).vcenter(),
    dsl::VBox().flex(1.f),
    deepal::tap([this] { previous_song(); }, deepal::icon("prev", 60.f, kLabelDay, kLabelNight).center())
      .fixed_size(88.f, 88.f).valignment(VerticalAlignment::Center).margin(Insets(0.f, 0.f, 24.f, 0.f)),
    deepal::tap([this] { toggle_play(); },
      dsl::Border().radius(58.f).background(tone(kPlayBgDay, kPlayBgNight))(
        dsl::When(playing_).keep_alive().center()
          .then(deepal::icon("pause", 70.f, kOnPlayDay, kOnPlayNight).center())
          .otherwise(deepal::icon("play", 70.f, kOnPlayDay, kOnPlayNight).center())), 58.f)
      .fixed_size(116.f, 116.f).margin(Insets(24.f, 0.f, 24.f, 0.f)),
    deepal::tap([this] { next_song(); }, deepal::icon("next", 60.f, kLabelDay, kLabelNight).center())
      .fixed_size(88.f, 88.f).valignment(VerticalAlignment::Center).margin(Insets(24.f, 0.f, 0.f, 0.f)),
    dsl::VBox().flex(1.f),
    deepal::tap([this] { show_queue(); }, deepal::icon("queue", 40.f, kLabelDay, kLabelNight).center())
      .fixed_size(88.f, 88.f).vcenter()
  ).visible(available_));

#ifdef __ANDROID__
  // 未授权或没有可读会话时只展示说明和下一步动作，不显示演示歌曲。
  unavailable_ = dsl::mount_into(*this, dsl::Layers().visible(!available_)(
    dsl::VBox(24).center()(
      deepal::icon("musicApp", 132.f).radius(36.f).hcenter(),
      deepal::label("音乐", style::kTitle, kLabelDay, kLabelNight, true).height(68.f),
      deepal::label(unavailable_text_, 30.f, kLabel2Day, kLabel2Night).height(44.f),
      deepal::tap([this] {
        if (media_permission_ < 1) {
          shell().request(ShellAction::MediaAccess);
        } else {
          show_queue();
        }
      }, dsl::Border().radius(48).background(style::surface())(
        deepal::label(unavailable_action_, style::kBody, style::kLink, style::kLinkDark, true)), 48.f)
        .fixed_size(328.f, 96.f).hcenter()
    )
  ));
#else
  build_queue();
#endif
}

#ifndef __ANDROID__
void Music::build_queue() {
  const auto close = [this] { close_queue(); };
  auto content = [this, close](Widget &parent) -> Widget * {
    // 浮层按窗口逻辑像素定位，内容按当前卡片设计尺寸缩放。
    return dsl::mount_into(parent, dsl::ViewBox()
      .design_size(width(), height())
      .stretch(yuri::ui::components::Stretch::Fill)
      .ref(queue_box_)(dsl::Layers()(
        backdrop(close, dsl::Border().radius(42).background(tone(kOverlayDay, kOverlayNight))),
        dsl::Border().radius(28).background(tone(kQueueBgDay, kQueueBgNight)).width(620).height(560)
          .align(Alignment::TopCenter).margin(Insets(32, 60)).padding(20)(
            dsl::VBox(16)(
              dsl::HBox().height(88).flex(0)(
                label("播放队列", 38, kLabelDay, kLabelNight, true).content_align(Alignment::CenterLeft).margin(Insets(12, 0)),
                tap(close, icon("close", 38, kLabelDay, kLabelNight).center()).fixed_size(88, 88)
              ),
              dsl::ScrollArea()(
                dsl::ForEach(std::vector<Song>(songs_)).key(&Song::title)
                  .item([this](const Song &song, const std::size_t index) { return make_queue_row(song, index); })
              )
            )
          )
      )));
  };
  dsl::Popup(queue_open_).placement(Placement::Cover).dismiss_on_escape().dismiss_on_focus_lost()
    .dismiss_on_outside_press().content(std::move(content)).install(*this);
}
#endif

#ifndef __ANDROID__
yuri::ui::dsl::Create Music::make_queue_row(const Song &song, const std::size_t index) {
  // 当前项背景、标题前缀与加粗都由同一个“是否当前项”表达式驱动
  const auto is_current = player_.map([index](const Player &player) { return player.current == index; });
  const auto title = player_.map([this, index](const Player &player) {
    return player.current == index ? std::format("当前 · {}", songs_[index].title) : songs_[index].title;
  });
  const auto highlight = combine(deepal::tone(kQueueActiveDay, kQueueActiveNight), is_current,
    [](const yuri::graphics::Color color, const bool active) { return active ? color : yuri::graphics::colors::transparent; });
  return deepal::tap([this, index] { select_song(index); close_queue(); toast("开始播放"); },
    dsl::Border().radius(18.f).background(highlight)(
      dsl::HBox().padding(Insets(20.f, 0.f, 18.f, 0.f))(
        dsl::VBox().flex(0.f).vcenter()(
          dsl::When(is_current).keep_alive().halignment(HorizontalAlignment::Left)
            .then(deepal::label(title, 30.f, kLabelDay, kLabelNight, true).height(44.f).margin(Insets(0.f, 2.f, 0.f, 0.f)))
            .otherwise(deepal::label(title, 30.f, kLabelDay, kLabelNight).height(44.f).margin(Insets(0.f, 2.f, 0.f, 0.f))),
          deepal::label(song.artist, 22.f, kLabel2Day, kLabel2Night).height(32.f).halignment(HorizontalAlignment::Left)),
        dsl::VBox().flex(1.f),
        deepal::label(format_time(song.duration_seconds), 24.f, kLabel2Day, kLabel2Night).valignment(VerticalAlignment::Center).halignment(HorizontalAlignment::Right))), 18.f)
    .height(96.f).margin(Insets(4.f, 0.f, 4.f, 0.f)).take();
}
#endif

void Music::layout_children() {
  const float panel_width = Widget::width();
  const float panel_height = Widget::height();
  wide_ = panel_width >= kWidePanelWidth && panel_height >= kWidePanelHeight;
  const bool wide = wide_.get();

  const auto bars = margin();
  background_->apply_layout_geometry(
    yuri::graphics::Rect::make_xywh(
      0.f, -bars.top, panel_width, panel_height + bars.top + bars.bottom
    )
  );
  header_->apply_layout_geometry(yuri::graphics::Rect::make_xywh(46.f, 30.f, std::max(0.f, panel_width - 72.f), 88.f));

  // 封面：窄布局在顶部居中，宽布局靠左垂直居中；投影按封面边长等比外扩
  const float cover_size = wide
    ? std::clamp(std::min(panel_width * 0.38f, panel_height - 220.f), 320.f, 740.f)
    : std::max(0.f, std::min(panel_width - 140.f, 435.f));
  const float cover_x = wide ? panel_width * 0.27f - cover_size * 0.5f : (panel_width - cover_size) * 0.5f;
  const float cover_y = wide ? panel_height * 0.5f - cover_size * 0.5f : 137.f;
  const float shadow_margin = cover_size * 52.f / 436.f;
  cover_shadow_->apply_layout_geometry(yuri::graphics::Rect::make_xywh(
    cover_x - shadow_margin, cover_y - shadow_margin, cover_size + shadow_margin * 2.f, cover_size + shadow_margin * 2.f));
  cover_->apply_layout_geometry(yuri::graphics::Rect::make_xywh(cover_x, cover_y, cover_size, cover_size));

  // 传输行：窄布局两端各留 42，宽布局与信息区同宽
  const float controls_width = std::min(panel_width * 0.42f, 840.f);
  transport_->apply_layout_geometry(yuri::graphics::Rect::make_xywh(
    wide ? panel_width * 0.52f : 42.f, wide ? panel_height - 366.f : panel_height - 178.f,
    wide ? controls_width : std::max(0.f, panel_width - 84.f), 116.f));

  // 信息区：从歌名中心上方半个行高到时间行底部，窄布局的纵向位置跟随封面底部
  const float cover_bottom = cover_y + cover_size;
  const float info_top = wide ? 326.f - 44.f : cover_bottom + 78.f - 30.f;
  const float info_bottom = wide ? 564.f + 54.f : cover_bottom + 217.f + 54.f;
  info_->apply_layout_geometry(yuri::graphics::Rect::make_xywh(
    wide ? panel_width * 0.52f : 66.f, info_top, wide ? controls_width : std::max(0.f, panel_width - 132.f),
    std::max(0.f, info_bottom - info_top)));

#ifdef __ANDROID__
  if (unavailable_ != nullptr)
    unavailable_->apply_layout_geometry(yuri::graphics::Rect::make_xywh(0.f, 0.f, panel_width, panel_height));
#else
  if (queue_box_ != nullptr) queue_box_->set_design_size(panel_width, panel_height);
#endif

  Widget::layout_children();
}

void Music::tick() {
#ifdef __ANDROID__
  // 播放进度由界面自己推进：以平台最近一次快照为起点，补偿此后经过的时间。
  const auto &session = media();
  auto position_ms = session.position_ms.get();
  if (session.playing.get() && session.speed.get() > 0.f) {
    const auto delta = std::chrono::duration_cast<std::chrono::milliseconds>(
      std::chrono::steady_clock::now() - session.position_at()
    ).count();
    if (delta > 0) {
      position_ms += static_cast<std::int64_t>(std::llround(static_cast<double>(delta) * session.speed.get()));
    }
  }
  if (session.duration_ms.get() > 0) {
    position_ms = std::clamp<std::int64_t>(position_ms, 0, session.duration_ms.get());
  } else {
    position_ms = std::max<std::int64_t>(0, position_ms);
  }
  if (std::chrono::steady_clock::now() >= seek_hold_) {
    set_elapsed(static_cast<int>(position_ms / 1000));
  }
#else
  const auto now = std::chrono::steady_clock::now();
  // 暂停、没有歌曲或刚拖动过进度时不推进，只刷新计时起点
  if (!player_.get().playing || songs_.empty() || now < seek_hold_) {
    origin_ = now;
    return;
  }
  if (!has_origin_) {
    origin_ = now;
    has_origin_ = true;
    return;
  }
  const auto seconds = std::chrono::duration_cast<std::chrono::seconds>(now - origin_).count();
  if (seconds <= 0) return;
  origin_ += std::chrono::seconds(seconds);
  int elapsed = elapsed_.get() + static_cast<int>(seconds);
  // 一首播完立即切到下一首，剩余秒数计入新歌
  int duration = songs_[player_.get().current].duration_seconds;
  while (elapsed >= duration && duration > 0) {
    elapsed -= duration;
    next_song();
    duration = songs_[player_.get().current].duration_seconds;
  }
  set_elapsed(elapsed);
#endif
}

#ifdef __ANDROID__
void Music::sync_media() {
  // 服务在一次 UI 任务里写完整份快照，这里整块同步，歌名、封面和状态来自同一首歌。
  const auto &session = media();
  media_permission_ = session.permission.get();
  const bool ready = media_permission_ > 0 && session.available.get();
  if (!ready) {
    available_ = false;
    title_ = std::string();
    artist_ = std::string();
    app_name_ = "音乐";
    duration_seconds_ = -1;
    has_artwork_ = false;
    artwork_.set({});
    playing_ = false;
    liked_ = false;
    favorite_supported_ = false;
    elapsed_ = 0;
    progress_ = 0.f;
    if (media_permission_ < 0) {
      unavailable_text_ = "正在读取正在播放的音乐";
      unavailable_action_ = "打开音乐";
    } else if (media_permission_ == 0) {
      unavailable_text_ = "需要允许读取正在播放的音乐";
      unavailable_action_ = "去授权";
    } else {
      unavailable_text_ = "暂无正在播放的音乐";
      unavailable_action_ = "打开音乐";
    }
    return;
  }

  available_ = true;
  title_ = session.title.get().empty() ? "未知歌曲" : session.title.get();
  artist_ = session.artist.get().empty() ? "未知歌手" : session.artist.get();
  app_name_ = session.app_name.get().empty() ? "音乐" : session.app_name.get();
  duration_seconds_ = session.duration_ms.get() > 0 ? static_cast<int>(session.duration_ms.get() / 1000) : -1;
  playing_ = session.playing.get();
  liked_ = session.rating_heart.get() > 0;
  favorite_supported_ = (session.actions.get() & kActionSetRating) != 0;
  artwork_ = session.artwork.get();
  has_artwork_ = artwork_.get() != nullptr;
}
#endif

void Music::show_queue() {
#ifdef __ANDROID__
  shell().request(ShellAction::LaunchMusicApp);
#else
  queue_open_ = true;
#endif
}

void Music::toggle_favorite() {
#ifdef __ANDROID__
  send_media_command(kMediaLike);
#else
  bool liked = false;
  edit_player([&liked](Player &player) {
    auto &flag = player.liked[player.current];
    flag = flag == 0 ? 1 : 0;
    liked = flag != 0;
  });
  toast(liked ? "已收藏" : "已取消收藏");
#endif
}

void Music::toggle_shuffle() {
#ifndef __ANDROID__
  bool shuffle = false;
  edit_player([&shuffle](Player &player) {
    player.shuffle = !player.shuffle;
    shuffle = player.shuffle;
  });
  toast(shuffle ? "随机播放" : "列表循环");
#endif
}

void Music::toggle_play() {
#ifdef __ANDROID__
  send_media_command(kMediaToggle);
#else
  bool playing = false;
  edit_player([&playing](Player &player) {
    player.playing = !player.playing;
    playing = player.playing;
  });
  has_origin_ = false;
  toast(playing ? "继续播放" : "已暂停");
#endif
}

void Music::next_song() {
#ifdef __ANDROID__
  send_media_command(kMediaNext);
#else
  if (songs_.empty()) return;
  const auto current = player_.get().current;
  auto target = (current + 1) % songs_.size();
  // 随机播放时跳过当前歌曲，步长取自单调时钟
  if (player_.get().shuffle && songs_.size() > 1) {
    const auto entropy = static_cast<std::uint64_t>(std::chrono::steady_clock::now().time_since_epoch().count());
    target = (current + 1 + entropy % (songs_.size() - 1)) % songs_.size();
  }
  select_song(target);
#endif
}

void Music::previous_song() {
#ifdef __ANDROID__
  send_media_command(kMediaPrevious);
#else
  if (songs_.empty()) return;
  if (elapsed_.get() > 3) {
    set_elapsed(0);
    has_origin_ = false;
    return;
  }
  select_song((player_.get().current + songs_.size() - 1) % songs_.size());
#endif
}

void Music::seek(const float progress) {
  const int duration = duration_seconds_.get();
  if (duration <= 0) return;
  const int seconds = static_cast<int>(std::lround(std::clamp(progress, 0.f, 1.f) * static_cast<float>(duration)));
  set_elapsed(seconds);
  // 进度条只在拖动时回调，松手后短暂停止推进，避免圆点被播放进度拉回
  seek_hold_ = std::chrono::steady_clock::now() + std::chrono::milliseconds(1200);
#ifdef __ANDROID__
  send_media_seek(static_cast<std::int64_t>(seconds) * 1000);
#else
  has_origin_ = false;
#endif
}

void Music::set_elapsed(const int seconds) {
  const int duration = duration_seconds_.get();
  const int clamped = duration > 0 ? std::clamp(seconds, 0, duration) : std::max(0, seconds);
  elapsed_ = clamped;
  progress_ = duration <= 0 ? 0.f : static_cast<float>(clamped) / static_cast<float>(duration);
}

#ifndef __ANDROID__
void Music::select_song(const std::size_t index) {
  if (songs_.empty()) return;
  const auto target = index % songs_.size();
  edit_player([target](Player &player) {
    player.current = target;
    player.playing = true;
  });
  has_origin_ = false;
  elapsed_ = 0;
  progress_ = 0.f;
}

void Music::close_queue() {
  queue_open_ = false;
}

void Music::toast(std::string text) const {
  shell().notify(std::move(text));
}
#endif

} // namespace deepal
