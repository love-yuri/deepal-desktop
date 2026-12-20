# 车机界面设计与验收

范围：Android 横屏宽度 2560，系统导航栏可能占用部分高度。所有桌面绘制的状态栏、卡片、底栏、弹层和空状态都执行 `$apple-design`。这里借鉴 HIG 的可读性、触控和反馈原则，不照搬 iPhone 导航，也不改写外部应用和系统窗口。原型色板见 `design/tokens.css`，C++ 组件与日夜语义色见 `src/ui/controls.cppm`。

## 信息层级

行车信息以车辆回报为准，布局切换时仍要让人能迅速找到车辆和空调。把车辆 SR 和续航作为左屏识别点；不拿静态图片替代丢失的画面。不要把调试读数、调节器、开关全部画成相同的按钮。

```text
默认   [              导航全屏              ]
三指左滑 [   车辆   ][        导航（占两格）        ]
三屏   [   车辆   ][    导航    ][  音乐  ]
应用   [     选中的应用           ][  车辆  ]
底栏   [主页 | ‹ 主驾温度 › 座椅 风扇] [应用入口] [前挡除霜 座椅 ‹ 副驾温度 › | 音量]
调试   [标题                         关闭]
       [实时读数和数据来源，非按钮         ]
       [主驾温度       风量       副驾温度]
       [开关组，执行结果读回后才更新       ]
```

- `layout.md › Visual hierarchy`：“Group related items to clearly express related information or functions.” 只读状态和可操作区域分别编组。固定宽度下，使用顶部与底部留白适应窗口高度。分屏比例缩略图要同时标注文字。
- `typography.md › Conveying hierarchy`：“Adjust font weight, size, and color as needed to emphasize important information and help people visualize hierarchy.” 使用系统字体，设计单位标题 44、正文 32、说明 26。Android 读取系统字号偏好，较小文字最多放大 20%；这不等同于完整支持任意大字重排。
- `accessibility.md › Mobility` 的 iOS 默认触控目标为 44×44 pt；本项目取 88×88 设计单位作为常用按钮基线，并非跨设备物理尺寸换算。`buttons.md › Best practices`：“Always include a press state for a custom button.” 点击反馈不代表车控成功。开关不能仅用颜色表示，前后除霜须有不同的轮廓与文字。
- `sheets.md › Best practices`：“Display only one sheet at a time from the main interface.” 关闭钮、点击遮罩和系统返回均能退出。`motion.md › Providing feedback`：“Let people cancel motion.” 控制面板与分屏菜单从启动控件中心聚成水滴，拖尾收拢后铺展为面板。开合各 210 ms，遮罩同步变化，关闭沿原路径倒放，展开中取消只回放已走过的部分。`motion.md › Best practices`：“Make motion optional.” 系统禁用动画时直接开合，分屏吸附也遵循此设置。
- `dark-mode.md › Best practices`：“Avoid offering an app-specific appearance setting.” Android 跟随系统；Windows 的时钟切换仅用于开发预览。
- `feedback.md › Best practices`：“Consider integrating status feedback into your interface.” 缺权限、无车况和不支持嵌入需要清楚反馈。不能将等待、点按或请求成功当成实际执行成功。
- 点击音效遵循系统触摸提示音，不提供桌面独立开关，也不内置音效文件。Android 通过 `AudioManager.playSoundEffect(AudioManager.FX_KEY_CLICK)` 请求系统音效，由系统按 `Settings.System.SOUND_EFFECTS_ENABLED`、系统流静音和系统音效资源配置决定是否播放及播放内容。普通按钮、应用格子、页码圆点和未进入拖动的分屏拖柄在点击动作前请求一次；空白遮罩、拖动、取消和禁用控件不播放。提示音关闭或系统流静音时应保持静音。Windows 预览不播放音效。

## 常驻栏与遮罩回归检查

- 常驻栏按 `design/index.html`、`design/cockpit.css` 和 `design/preview-light.png` 对齐，不能因缺数据移除图标或把面板内的控件平铺到底栏。左右控制区各宽 744，间距 32。风扇和温度打开空调面板，风量、后窗除霜在面板内调节；座椅入口打开原厂空调应用，不模拟加热状态。
- 顶栏固定保留温度、挡位、大灯、记录仪、蓝牙、Wi-Fi、蜂窝网络、通知和头像的位置。Wi-Fi 表示连接状态，蓝牙表示音频设备已连接，蜂窝制式及信号取自系统回调。没有蜂窝服务时不写死 5G，未收到录像状态时不亮红点。
- 卡片顶部的三点拖柄沿用 `buttons.md › Best practices` 的按压反馈，但可见反馈缩小为 88×60 的胶囊，居中于原有 168×88 触控区。`DragHandle` 按下后捕获指针并同步给平台：直到松开或系统取消，只响应移动事件，其它控件的悬停、滚轮、额外按键以及 Android 单指滚动转换都不能打断拖动。松开后恢复悬停，未超过阈值的按压仍打开分屏布局菜单。
- 桌面默认全屏显示导航面板；从导航卡片起手的三指左滑进入左侧车辆卡片（744）、右侧导航占两格（1728）的布局，三指右滑回到导航全屏。车辆卡片左上角显示当前车速（数值 144 粗体、单位 42 粗体并采用次文字色，数值与 `km/h` 的字形底边对齐），无有效读数时显示 `--` 和单位，不再重复续航与电量。顶栏左侧按头像、P/R/N/D 挡位、续航与电量、大灯排列；右侧按行车记录仪、蜂窝网络、Wi-Fi、蓝牙、通知、时间和天气排列，续航和电量只在顶栏显示。续航区最小宽度为 144，无独立底色。发动机图标、里程和 km 单位并排居中，图标和单位用次文字色。下方高 5 的绿色细线按电量百分比填充。两组之间只用大块空白分隔，时间天气前保留一条分隔线。头像、Wi-Fi 和通知保持 88×88 触控区，右侧图标间距为 20；Wi-Fi 与通知的可见底色只比 42×42 图标外扩 7，为 56×56 圆形（原型悬停、原生按下），不铺满触控区。
- 回归测试须分别覆盖关闭钮、系统返回、轻点空白和按住空白再松手。空白遮罩不加按压底色，不做缩放。录屏检查按住期间边缘不露底、中心不变暗，松手后面板收回原控件。调试、空调和分屏菜单均需检查。另测从主副驾温度打开同一个面板时起点是否更新，以及展开途中轻点空白能否连续折返且不触发底层控件。

## 验收基线

用技能附带的 `scripts/contrast.mjs --fg '#前景' --bg '#背景'` 检查。以下为不透明底色与文字的计算比值，不能替代实车屏幕和环境光测试。

| 配对 | 日间 | 夜间 |
| --- | --- | --- |
| 强调文字 / 面板 | #104EA6 / #FFFFFF，7.89:1 | #9BCEFF / #222428，9.38:1 |
| 次文字 / 底色 | #475364 / #E5EBF3，6.51:1 | #C6D1DF / #222428，10.06:1 |
| 主文字 / 车辆背景 | #171834 / #CBDFF5，12.67:1 | #F4F7FF / #537199，4.68:1 |
| 白字 / 强调按钮 | #FFFFFF / #115FCC，5.94:1 | 同日间 |

2026-12-19，API 33 平板横屏 2560×1600。水滴动画在日间模式下录屏检查了风扇、主副驾温度、通知、分屏菜单和车辆调试。轻点空白、按住空白再松手、关闭钮和 Android 返回均沿原路径收回。副驾温度展开途中点空白，面板从当前进度折返。

此前已核对日夜主屏、调试、空调、分屏和全部应用。Pixel Journey 的 `graphics_test` 通过 22 项，其中 `alpha_layer` 增加子控件嵌套 save/restore 的回归用例。平板不提供车辆读数、渲染服务和空调控制权限；应用卡片因副屏限制降级。TalkBack 语义树、最大字号全屏重排、实车强光和授权车控仍需单独验收。
