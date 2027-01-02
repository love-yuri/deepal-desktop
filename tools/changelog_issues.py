"""从一次推送中的更新日志条目找出要完成的 Issue。默认只预览，不访问 GitHub。"""

import argparse
import json
import os
import re
import subprocess
import sys
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CHANGELOG = "docs/更新日志.md"
REPO = "love-yuri/deepal-desktop"
WEB = f"https://github.com/{REPO}"
ENTRY = re.compile(
    r"^ {0,3}(?:[0-9]+\.|[-*+])\s+(修复|实现)\s+"
    rf"(?:#([1-9][0-9]*)|\[#([1-9][0-9]*)\]\({re.escape(WEB)}/issues/\3\))"
    r"(?:@(\S+))?(?:\s|$)"
)


def entries(markdown: str) -> dict[int, tuple[str, str]]:
    result = {}
    fence = ""
    for line in re.sub(r"<!--.*?(?:-->|\Z)", "", markdown, flags=re.S).splitlines():
        if fence:
            if re.fullmatch(rf" {{0,3}}{fence[0]}{{{len(fence)},}}\s*", line):
                fence = ""
        elif match := re.match(r"^ {0,3}(`{3,}|~{3,})", line):
            fence = match[1]
        elif match := ENTRY.match(line):
            action, plain, linked, commit = match.groups()
            number = int(plain or linked)
            result[number] = (action, commit or "")
    return result


def git(*args: str) -> str:
    return subprocess.check_output(["git", *args], cwd=ROOT, encoding="utf-8").rstrip()


def snapshot(revision: str) -> dict[int, tuple[str, str]]:
    if not git("ls-tree", "--name-only", revision, "--", CHANGELOG):
        return {}
    return entries(git("show", f"{revision}:{CHANGELOG}"))


def resolutions(before: str, after: str) -> dict[int, tuple[str, str]]:
    git("merge-base", "--is-ancestor", before, after)
    previous, current = snapshot(before), snapshot(after)
    pending = set()
    result = {}
    for number, (action, override) in current.items():
        # 修改措辞、排序不触发，单独更正提交 ID 可以重试。
        if number in previous and previous[number][1] == override:
            continue
        if override:
            result[number] = (action, override)
        else:
            pending.add(number)
    if not pending:
        return result

    # 一次推送可能包含多个提交。只处理最终保留的新增编号，追溯首次写入它的提交。
    history = git("log", "--reverse", "--topo-order", "--format=%H",
                  f"{before}..{after}", "--", CHANGELOG)
    for revision in history.splitlines():
        for number in pending.intersection(snapshot(revision)):
            result[number] = (current[number][0], revision)
            pending.remove(number)
        if not pending:
            break
    if pending:
        raise ValueError(f"找不到新增 Issue 对应的提交：{sorted(pending)}")
    return result


def commit_id(prefix: str, after: str) -> str:
    if not re.fullmatch("[0-9a-fA-F]{7,40}", prefix):
        raise ValueError("提交 ID 应为 7 至 40 位十六进制字符")
    commit = git("rev-parse", "--verify", f"{prefix}^{{commit}}")
    if not commit.startswith(prefix.lower()):
        raise ValueError(f"{prefix} 未解析到对应的提交")
    git("merge-base", "--is-ancestor", commit, after)
    return commit


def api(url: str, method: str = "GET", **payload):
    request = urllib.request.Request(
        url, method=method,
        headers={
            "Authorization": f"Bearer {os.environ['GITHUB_TOKEN']}",
            "Accept": "application/vnd.github+json",
            "Content-Type": "application/json",
        },
        data=json.dumps(payload).encode() if payload else None,
    )
    with urllib.request.urlopen(request, timeout=20) as response:
        return json.load(response)


def already_replied(url: str, marker: str) -> bool:
    page = 1
    while True:
        comments = api(f"{url}/comments?per_page=100&page={page}")
        if any((c.get("user") or {}).get("login") == "github-actions[bot]" and marker in c["body"]
               for c in comments):
            return True
        if len(comments) < 100:
            return False
        page += 1


def complete(number: int, action: str, commit: str) -> None:
    url = f"https://api.github.com/repos/{REPO}/issues/{number}"
    issue = api(url)
    if issue["url"] != url or "pull_request" in issue or issue["state"] != "open":
        print(f"跳过 #{number}，只处理本仓库中打开的 Issue")
        return

    # 评论成功但关闭失败时，重新运行工作流只需补做关闭操作。
    marker = f"<!-- changelog:{commit} -->"
    if already_replied(url, marker):
        if issue.get("state_reason") == "reopened":
            print(f"跳过已重新打开的 #{number}，该提交已回复过")
            return
    else:
        link = f"[`{commit[:8]}`]({WEB}/commit/{commit})"
        api(f"{url}/comments", "POST", body=f"已在提交 {link} 中{action}，感谢反馈！\n\n{marker}")
    updated = api(url, "PATCH", state="closed", state_reason="completed")
    if updated["state"] != "closed" or updated["state_reason"] != "completed":
        raise RuntimeError("GitHub 未确认已完成")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", help="推送前的提交，如 origin/main")
    parser.add_argument("after", nargs="?", default="HEAD", help="推送后的提交，默认 HEAD")
    parser.add_argument("--apply", action="store_true", help="使用 GITHUB_TOKEN 回复并关闭 Issue")
    args = parser.parse_args()
    if args.apply and not os.getenv("GITHUB_TOKEN"):
        parser.error("--apply 需要 GITHUB_TOKEN")
    changes = resolutions(args.before, args.after)
    if not changes:
        print("更新日志中没有需要处理的新 Issue")
    failed = False
    for number, (action, prefix) in sorted(changes.items()):
        try:
            commit = commit_id(prefix, args.after)
            print(f"{action} #{number} → {WEB}/commit/{commit}")
            if args.apply:
                complete(number, action, commit)
        except (OSError, RuntimeError, ValueError, subprocess.CalledProcessError) as error:
            print(f"处理 #{number} 失败：{error}", file=sys.stderr)
            failed = True
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())
