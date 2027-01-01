"""在 Windows 上构建两种 Android APK、Windows x64 压缩包和发布说明。"""

import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.request
from datetime import datetime, timedelta
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile

ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT / "output"
RELEASE = OUTPUT / "release"
FULL = "deepal-desktop-amap.apk"
STANDALONE = "deepal-desktop.apk"
WINDOWS = "deepal-desktop-windows-x64.zip"


def git(*args: str) -> str:
    return subprocess.check_output(["git", *args], cwd=ROOT, encoding="utf-8").strip()


def github_release(remote: str) -> tuple[str, datetime] | None:
    match = re.search(r"github\.com[:/]([\w.-]+/[\w.-]+?)(?:\.git)?/?$", remote)
    if not match:
        raise ValueError("origin 不是 GitHub 仓库")
    url = f"https://api.github.com/repos/{match[1]}/releases?per_page=100"
    request = urllib.request.Request(url)
    token = os.getenv("GH_TOKEN") or os.getenv("GITHUB_TOKEN")
    if token:
        request.add_header("Authorization", f"Bearer {token}")
    with urllib.request.urlopen(request, timeout=8) as response:
        releases = json.load(response)
    published = [r for r in releases if not r["draft"] and r["published_at"]]
    if not published:
        return None
    latest = max(published, key=lambda r: r["published_at"])
    return latest["tag_name"], datetime.fromisoformat(latest["published_at"].replace("Z", "+00:00"))


def release_range() -> tuple[str, list[str]]:
    try:
        previous = github_release(git("remote", "get-url", "origin"))
        if previous:
            tag, published = previous
            # Git 的 --since 包含边界秒，排除发布当秒及更早的提交。
            start = published + timedelta(seconds=1)
            return f"自 `{tag}` 发布（{published.astimezone():%Y-%m-%d %H:%M:%S %z}）后", [
                f"--since-as-filter={start.isoformat()}", "HEAD"
            ]
        return "首次发布", ["HEAD"]
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        print(f"[WARN] 无法查询 GitHub Releases（{error}），改用 Git 标签。")

    # 网页发布时创建的标签可能尚未同步到本地。只拉取标签，不更新分支。
    if "origin" in git("remote").splitlines():
        try:
            subprocess.run(
                ["git", "fetch", "--quiet", "--no-write-fetch-head", "--no-recurse-submodules",
                 "origin", "refs/tags/*:refs/tags/*"],
                cwd=ROOT, check=True, timeout=15, env={**os.environ, "GIT_TERMINAL_PROMPT": "0"},
            )
        except subprocess.SubprocessError:
            print("[WARN] 标签同步失败，使用本地标签。")
    if git("tag", "--merged", "HEAD"):
        tag = git("describe", "--tags", "--abbrev=0", "HEAD")
        return f"自 Git 标签 `{tag}` 后", [f"refs/tags/{tag}..HEAD"]
    return "未找到历史发布或标签", ["HEAD"]


def write_notes(path: Path) -> None:
    scope, revisions = release_range()
    now = datetime.now().astimezone()
    commits = git("log", "-20", f"--until={now.isoformat()}", "--encoding=UTF-8",
                  "--format=- %s (`%h`)", *revisions, "--")
    path.write_text(
        f"## 下载\n\n"
        f"- `{FULL}` Android 完整版，含高德地图和 CarLink\n"
        f"- `{STANDALONE}` Android 普通版，不含内置地图\n"
        f"- `{WINDOWS}` Windows x64 预览版，含 MSVC 运行时\n\n"
        f"## 更新记录\n\n"
        f"{scope}，截至 {now:%Y-%m-%d %H:%M:%S %z}，最多列出最近 20 条提交。\n\n"
        f"{commits or '暂无新提交。'}\n",
        encoding="utf-8",
    )


def windows_binaries() -> list[Path]:
    # 从本次 CMake 构建所用的 VS 定位 dumpbin 和官方可再发行运行时。
    cache = (ROOT / "build/release/CMakeCache.txt").read_text(encoding="utf-8")
    match = re.search(r"^CMAKE_LINKER:FILEPATH=(.+)$", cache, re.MULTILINE)
    if not match:
        raise RuntimeError("找不到 Windows 构建使用的 MSVC 链接器")
    dumpbin = Path(match[1]).with_name("dumpbin.exe")
    vc = next(parent for parent in dumpbin.parents if parent.name.lower() == "vc")
    redist = vc / "Redist/MSVC"
    crt = max(redist.glob("14.*/x64/Microsoft.VC*.CRT"), default=None,
              key=lambda p: tuple(map(int, p.parents[1].name.split("."))))
    if not crt or not all((crt / dll).is_file() for dll in ("msvcp140.dll", "vcruntime140.dll")):
        raise RuntimeError(f"缺少 x64 MSVC 可再发行运行时，请检查 {redist}")
    print(f"[RELEASE] MSVC CRT: {crt}")
    files = {p.name.lower(): p for p in crt.glob("*.dll")}

    # 递归解析应用的本地 DLL 依赖，避开输出目录中遗留的测试文件。
    windows = OUTPUT / "windows"
    pending = [windows / "deepal-desktop.exe"]
    while pending:
        binary = pending.pop()
        files[binary.name.lower()] = binary
        imports = subprocess.check_output([dumpbin, "/nologo", "/dependents", binary])
        for raw in re.findall(rb"(?im)^\s*([\w.-]+\.dll)\s*$", imports):
            name = raw.decode().lower()
            if name in files or name.startswith(("api-ms-", "ext-ms-")):
                continue
            dependency = windows / name
            if dependency.is_file():
                pending.append(dependency)
            elif not (Path(os.environ["SystemRoot"]) / "System32" / name).is_file():
                raise RuntimeError(f"{binary.name} 缺少依赖 {name}")
    return list(files.values())


def package_windows(path: Path) -> None:
    with ZipFile(path, "w", compression=ZIP_DEFLATED) as archive:
        for binary in windows_binaries():
            archive.write(binary, binary.name)
        # CMake 增量同步不会删除旧资源，直接从项目资源目录打包。
        for resource in sorted((ROOT / "resources").rglob("*")):
            if resource.is_file():
                archive.write(resource, resource.relative_to(ROOT))


def main() -> None:
    if not (ROOT / "deepal-amap/merge.py").is_file():
        raise RuntimeError("完整发布需要 deepal-amap/merge.py，请先按 README 准备高德与 CarLink。")

    subprocess.run(["cmd", "/d", "/c", "build-android.bat"], cwd=ROOT, check=True)
    subprocess.run(["cmd", "/d", "/c", "build-android.bat", "-no-amap"], cwd=ROOT, check=True)
    apks = [OUTPUT / "android" / name for name in (FULL, STANDALONE)]
    subprocess.run([sys.executable, "-I", "tools/check_sr_apk.py", *apks], cwd=ROOT, check=True)
    subprocess.run(["cmd", "/d", "/c", "build-win.bat"], cwd=ROOT, check=True)

    # 全部构建、校验、打包成功后再替换同名文件，保留发布目录中的其他文件。
    with tempfile.TemporaryDirectory(dir=OUTPUT, prefix=".release-") as temp:
        stage = Path(temp)
        for apk in apks:
            shutil.copyfile(apk, stage / apk.name)
        package_windows(stage / WINDOWS)
        write_notes(stage / "release-note.md")
        RELEASE.mkdir(exist_ok=True)
        for artifact in stage.iterdir():
            artifact.replace(RELEASE / artifact.name)
            print(f"[OK] {RELEASE / artifact.name}")


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, subprocess.CalledProcessError) as error:
        sys.exit(f"[ERROR] {error}")
