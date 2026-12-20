# 深蓝l06车机桌面

## 项目文件

1. 本项目完全使用cpp23、opengl来构建ui，使用kotlin来连接Android
2. 深蓝原厂车机apk在 c:\love-yuri\deepal\apks目录下
3. 原厂apk和部分反编译的代码在 c:\love-yuri\deepal下, 车机信息在C:\love-yuri\deepal\vulkan.md下
4. 本次构建ui只需要考虑宽度为 2560的界面就行了至于高于因为最终可能不会隐藏导航栏所以可能没有1440那么高
5. 所有桌面界面（包括弹层、应用卡片、调试页和不可用状态）按 `$apple-design` 审查，沿用 `design/tokens.css` 和 `src/ui/controls.cppm` 的语义色、字号与控件。验收要求见 `docs/ui-guidelines.md`。
6. Android 只展示设备实际数据；没有授权或数据时标明不可用，不用演示数据替代，不把下发命令当成执行结果。
7. 构建新版 Android APK 后，默认通过 ADB 推送到已连接的目标车机并保留数据覆盖安装（`-r`），核对安装结果和 APK 的 SHA-256。用户另有要求时按当次要求执行。
