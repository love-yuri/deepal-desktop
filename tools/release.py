"""构建两个 Android APK 和 Windows x64 压缩包，按更新日志发布 GitHub Release。"""

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.error
import urllib.request
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile

ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT / "output"
RELEASE = OUTPUT / "release"
CHANGELOG = ROOT / "docs/更新日志.md"
FULL = "deepal-desktop-amap.apk"
STANDALONE = "deepal-desktop.apk"
WINDOWS = "deepal-desktop-windows-x64.zip"
ARTIFACTS = {
    FULL: "Android 完整版，含高德地图和 CarLink",
    STANDALONE: "Android 普通版，不含内置地图",
    WINDOWS: "Windows x64 预览版，含 MSVC 运行时",
}


def git(*args: str) -> str:
    return subprocess.check_output(["git", *args], cwd=ROOT, encoding="utf-8").strip()


def repository() -> str:
    remote = git("remote", "get-url", "--push", "origin")
    match = re.fullmatch(r"(?:https://|ssh://git@|git@)github\.com[:/]([\w.-]+/[\w.-]+?)(?:\.git)?", remote)
    if not match:
        raise RuntimeError("origin 的推送地址必须指向 github.com 上的仓库")
    return match[1]


def next_version(version: str) -> str:
    major, minor = map(int, version.split("."))
    return f"{major + 1}.0" if minor == 9 else f"{major}.{minor + 1}"


def changelog(text: str) -> tuple[str, str]:
    # 只取最新二级标题的正文，排除维护说明和历史版本。
    visible = re.sub(r"<!--.*?-->", "", text, flags=re.S)
    sections = re.split(r"^##[ \t]+", visible, maxsplit=2, flags=re.M)
    if len(sections) < 2:
        raise ValueError("更新日志缺少版本标题，例如 ## 1.1")
    version, _, body = sections[1].partition("\n")
    version = version.strip()
    if not re.fullmatch(r"[1-9][0-9]*\.[0-9]", version):
        raise ValueError(f"更新日志版本格式错误：{version}，请使用 1.0、1.1 等版本号")
    if not any(line.strip() and not line.startswith("#") for line in body.splitlines()):
        raise ValueError(f"更新日志 {version} 还没有内容，请先填写本次变更")
    return version, body.strip()


def release_notes(repo: str, version: str, body: str) -> str:
    base = f"https://github.com/{repo}"
    downloads = "\n".join(
        f"- [{name}]({base}/releases/download/{version}/{name}) {title}"
        for name, title in ARTIFACTS.items()
    )

    # 保留已经写好的 Markdown 链接和行内代码。@提交号仅供关单脚本使用。
    def link(match: re.Match) -> str:
        if match["number"]:
            number = match["number"]
            return f"[#{number}]({base}/issues/{number})"
        return match["linked"] or match[0]

    body = re.sub(
        r"`[^`\n]*`|(?P<linked>\[#[0-9]+\]\([^)]+\))(?:@[0-9a-fA-F]{7,40}\b)?|\[[^\]\n]*\]\([^)]+\)"
        r"|(?<![a-zA-Z0-9_/#])#(?P<number>[1-9][0-9]*)(?:@[0-9a-fA-F]{7,40}\b)?",
        link, body,
    )
    return f"## 下载\n\n{downloads}\n\n## {version}\n\n{body}\n"


def advance_changelog(version: str, original: str) -> None:
    if CHANGELOG.read_text(encoding="utf-8") != original:
        raise RuntimeError("Release 已发布，但更新日志在发布期间发生变化，已保留本地修改")
    following = next_version(version)
    template = f"## {following}\n\n### features\n\n### changes\n\n### bug fix\n\n"
    start = re.search(rf"^##[ \t]+{re.escape(version)}[ \t]*$", original, re.M)
    if not start:
        raise ValueError("找不到本次版本的标题")
    updated = original[:start.start()] + template + original[start.start():]
    newline = "\r\n" if b"\r\n" in CHANGELOG.read_bytes() else "\n"
    with tempfile.TemporaryDirectory(dir=CHANGELOG.parent) as temp:
        staged = Path(temp) / CHANGELOG.name
        staged.write_text(updated, encoding="utf-8", newline=newline)
        staged.replace(CHANGELOG)
    print(f"[OK] 已在本地更新日志中预留 {following}，请随下一次改动提交。")


def github_token() -> str:
    token = os.getenv("GH_TOKEN") or os.getenv("GITHUB_TOKEN")
    if not token and shutil.which("gh"):
        auth = subprocess.run(["gh", "auth", "token", "--hostname", "github.com"],
                              capture_output=True, text=True)
        if auth.returncode == 0:
            token = auth.stdout.strip()
    if not token:
        raise RuntimeError("请先运行 gh auth login，或配置有仓库 Contents 写权限的 GH_TOKEN / GITHUB_TOKEN")
    return token


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return "sha256:" + digest.hexdigest()


class GitHub:
    def __init__(self, repo: str):
        self.repo = repo
        self.token = github_token()

    def request(self, path: str, method: str = "GET", *, file: Path | None = None, **fields):
        host = "uploads.github.com" if file else "api.github.com"
        url = f"https://{host}/repos/{self.repo}/releases{path}"
        headers = {"Authorization": f"Bearer {self.token}", "Accept": "application/vnd.github+json"}
        try:
            if file:
                # 完整 APK 有数百 MB，直接将文件流作为请求体。
                headers["Content-Type"] = "application/octet-stream"
                headers["Content-Length"] = str(file.stat().st_size)
                with file.open("rb") as stream:
                    request = urllib.request.Request(url, data=stream, headers=headers, method=method)
                    with urllib.request.urlopen(request, timeout=600) as response:
                        return json.load(response)
            headers["Content-Type"] = "application/json"
            data = json.dumps(fields).encode() if fields else None
            request = urllib.request.Request(url, data=data, headers=headers, method=method)
            with urllib.request.urlopen(request, timeout=30) as response:
                return None if response.status == 204 else json.load(response)
        except urllib.error.HTTPError as error:
            raise RuntimeError(f"GitHub {method} {path} 失败，HTTP {error.code}：{error.reason}") from error

    def find_release(self, version: str, head: str) -> dict | None:
        # 按标签查询单个版本不返回未发布的草稿。
        page = 1
        while True:
            releases = self.request(f"?per_page=100&page={page}")
            for release in releases:
                if release["tag_name"] != version:
                    continue
                if release["draft"] and f"<!-- deepal-release:{head} -->" not in (release["body"] or ""):
                    raise RuntimeError(f"已存在其他来源的 {version} 草稿，未覆盖")
                return release
            if len(releases) < 100:
                return None
            page += 1

    def publish(self, version: str, head: str, notes: str) -> str:
        draft = self.find_release(version, head)
        marker = f"<!-- deepal-release:{head} -->"
        if not draft:
            draft = self.request("", "POST", tag_name=version, target_commitish=head,
                                 name=version, body=notes + marker, draft=True)
        if not draft["draft"]:
            raise RuntimeError(f"Release {version} 已存在，未覆盖")

        release_id = draft["id"]
        existing = {asset["name"]: asset for asset in draft["assets"]}
        if existing.keys() - ARTIFACTS.keys():
            raise RuntimeError("草稿中存在额外附件，请先检查该草稿")
        for name in ARTIFACTS:
            path = RELEASE / name
            digest = sha256(path)
            asset = existing.get(name)
            if (asset and asset["state"] == "uploaded" and asset.get("digest") == digest
                    and asset["size"] == path.stat().st_size):
                print(f"[OK] 复用已校验的 {name}")
                continue
            if asset:
                # 只替换本次脚本草稿里的残缺文件或重新构建后内容变化的附件。
                self.request(f"/assets/{asset['id']}", "DELETE")
            print(f"[UPLOAD] {name} ({path.stat().st_size:,} bytes)")
            asset = self.request(f"/{release_id}/assets?name={name}", "POST", file=path)
            if (asset["name"] != name or asset["state"] != "uploaded"
                    or asset["size"] != path.stat().st_size or asset.get("digest") != digest):
                raise RuntimeError(f"附件校验失败：{name}，已保留草稿")
        published = self.request(f"/{release_id}", "PATCH", body=notes, draft=False, make_latest="true")
        if published["draft"] or published["tag_name"] != version:
            raise RuntimeError("GitHub 未确认发布成功")
        return published["html_url"]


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


def build(notes: str) -> None:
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
        (stage / "release-note.md").write_text(notes, encoding="utf-8")
        RELEASE.mkdir(exist_ok=True)
        for artifact in stage.iterdir():
            artifact.replace(RELEASE / artifact.name)
            print(f"[OK] {RELEASE / artifact.name}")


def check_version(version: str, head: str) -> bool:
    """远端没有发布过的版本从 1.0 开始。允许同一提交在推送成功后续传。"""
    remote = git("remote", "get-url", "--push", "origin")
    refs = {}
    for line in git("ls-remote", "--tags", remote).splitlines():
        sha, ref = line.split()
        refs[ref.removeprefix("refs/tags/")] = sha
    tags = [tag for tag in refs if re.fullmatch(r"[1-9][0-9]*\.[0-9]", tag)]
    latest = max(tags, key=lambda tag: tuple(map(int, tag.split("."))), default=None)
    if latest == version and refs.get(version + "^{}", refs[version]) == head:
        return True
    expected = next_version(latest) if latest else "1.0"
    if version != expected:
        raise ValueError(f"远端最新版本为 {latest or '无'}，应发布 {expected}，更新日志当前为 {version}")
    return False


def check_workspace() -> tuple[str, str]:
    if git("status", "--porcelain"):
        raise RuntimeError("请先提交本次发布的代码和更新日志，避免构建产物与标签不一致。只打包可用 --local-only")
    return git("rev-parse", "HEAD"), git("branch", "--show-current")


def push(version: str, head: str, branch: str) -> None:
    tag = f"refs/tags/{version}"
    if git("tag", "--list", version):
        if git("rev-parse", f"{tag}^{{commit}}") != head:
            raise RuntimeError(f"本地标签 {version} 已指向其他提交，未覆盖")
    else:
        git("tag", version, head)
    # 不推送其他本地标签。分支非快进等错误也不能单独留下一个远端版本。
    refs = [f"{head}:refs/heads/{branch}"] if branch else []
    git("push", "--atomic", "--no-follow-tags", "origin", *refs, f"{tag}:{tag}")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--preview", action="store_true", help="核对远端标签并预览发布说明，不构建或写入")
    modes.add_argument("--local-only", action="store_true", help="只构建和打包，不推送或发布")
    args = parser.parse_args()
    repo = repository()
    original = CHANGELOG.read_text(encoding="utf-8")
    version, body = changelog(original)
    notes = release_notes(repo, version, body)
    if args.local_only:
        build(notes)
        return

    head, branch = (git("rev-parse", "HEAD"), "") if args.preview else check_workspace()
    pushed = check_version(version, head)
    print(f"[RELEASE] {repo}  {version}  {head[:12]}  下一版 {next_version(version)}")
    if args.preview:
        print(notes)
        return

    github = GitHub(repo)
    existing = github.find_release(version, head)
    if existing and not existing["draft"]:
        uploaded = {asset["name"] for asset in existing["assets"] if asset["state"] == "uploaded"}
        if not pushed or not ARTIFACTS.keys() <= uploaded:
            raise RuntimeError(f"Release {version} 已存在，未覆盖")
        print(f"[OK] 该提交已发布：{existing['html_url']}")
    else:
        build(notes)
        if check_workspace() != (head, branch) or CHANGELOG.read_text(encoding="utf-8") != original:
            raise RuntimeError("构建期间提交、分支或更新日志发生了变化，已停止发布")
        push(version, head, branch)
        print(f"[OK] 已推送标签 {version}")
        print(f"[OK] 已发布 {github.publish(version, head, notes)}")
    advance_changelog(version, original)


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, ValueError, subprocess.CalledProcessError) as error:
        sys.exit(f"[ERROR] {error}")
