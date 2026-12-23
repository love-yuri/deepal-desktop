# 深蓝l06车机桌面

## 项目文件

1. 编写任何cpp代码请按照 libs/pixel-journey/docs/style.md 进行审查规范
2. 本项目完全使用cpp23、opengl来构建ui，使用kotlin来连接Android
3. 本次构建ui只需要考虑宽度为 2560x1440的界面就行了
4. 所有桌面界面（包括弹层、应用卡片、调试页和不可用状态）先在 `design` 里将html按 `$apple-design` 审查，审查通过后才允许迁移到cppm，同时迁移过的cppm依然要重复本次验收。验收要求见 `docs/ui-guidelines.md`，同时要保证设计稿和cppm的界面一致。
5. Android 只展示设备实际数据；没有授权或数据时标明不可用，不用演示数据替代
6. 构建新版 Android APK 后，默认通过 ADB 推送到已连接的目标车机并保留数据覆盖安装（`-r`），核对安装结果和 APK 的 SHA-256。用户另有要求时按当次要求执行。
