# 打包与发布

在 Windows 上从仓库根目录运行 [`tools\release.bat`](../tools/release.bat)。**直接双击或不带参数运行会推送当前分支和版本标签，并公开发布 GitHub Release。**

| 目的 | PowerShell 命令 |
| --- | --- |
| 核对远端标签，预览版本号和发布说明 | `.\tools\release.bat --preview` |
| 只在本地构建和打包 | `.\tools\release.bat --local-only` |
| 构建、推送并发布 | `.\tools\release.bat` |

## 准备环境

- 构建需要 Python 3.10+、[Windows 和 Android 工具链](../README.md#build)，以及[高德与 CarLink 依赖](../README.md#android-files)。
- 正式发布需要 Git 能推送到 `origin`。上传附件还需要通过 [GitHub CLI](https://cli.github.com/) 运行 `gh auth login`，或设置对本仓库有 [Contents 写权限](https://docs.github.com/en/rest/releases/releases#create-a-release)的 `GH_TOKEN` 或 `GITHUB_TOKEN` 环境变量。

## 准备更新日志

在[更新日志](更新日志.md)顶部的版本下填写本次变更。版本号从 `1.0` 开始，按远端最新标签递增，`1.9` 的下一版是 `2.0`。Git 标签和 Release 使用桌面版本号，Android 清单保留高德要求的版本号。

Release 正文只包含当前版本的记录。脚本会把 `修复 #2`、`实现 #8` 等条目中的编号转成 Issue 链接。补记时可以写 `修复 #5@cbe7893`，发布说明中只显示可点击的 `#5`。

## 正式发布

1. 提交代码和更新日志，保持工作区干净。运行 `--preview` 核对版本号和正文。
2. 运行 `.\tools\release.bat`。构建和校验通过后，脚本给当前提交打标签，将分支和标签一起推送到 `origin`。
3. 推送成功后，脚本将三个附件上传至 GitHub Release 草稿。附件大小和 SHA-256 校验通过后，脚本公开发布该版本。
4. 发布成功后，脚本在本地更新日志顶部插入下一版的空白章节，保留历史记录。新章节随下次改动一起提交。

如果上传中断，可在同一提交上重新运行。脚本会复用草稿中内容相同的附件。遇到同名标签指向其他提交或已有其他来源的草稿时，脚本会停止，保留原有内容。

## 本地产物

构建成功后，文件保存在 `output/release/`。

| 文件 | 内容 |
| --- | --- |
| `deepal-desktop-amap.apk` | Android 完整版，内置高德地图和 CarLink |
| `deepal-desktop.apk` | Android 普通版，使用车机已安装的地图 |
| `deepal-desktop-windows-x64.zip` | Windows x64 预览版，包含资源、依赖 DLL 和 MSVC 运行时，解压后运行 `deepal-desktop.exe` |
| `release-note.md` | 包含下载链接和本版更新日志的 Release 正文，不作为附件上传 |

两份 APK 沿用 `build-android.bat` 的签名配置，默认使用本机的 `~/.android/debug.keystore`。如需覆盖安装，请保留原签名密钥。
