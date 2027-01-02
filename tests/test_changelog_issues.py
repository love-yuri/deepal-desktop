"""在项目根目录运行 python -m unittest discover -s tests，不访问 GitHub。"""

import io
import os
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import call, patch

from tools import changelog_issues as issues


class ChangelogTest(unittest.TestCase):
    def test_only_explicit_local_issues(self):
        text = f"""# 更新日志
<!--
1. 修复 #1 注释
-->
~~~md
2. 实现 #2 示例
~~~
1. 相关 #3
2. 修复 [#4](https://github.com/other/project/issues/4) 其他仓库
3. 修复 [#5]({issues.WEB}/issues/6) 编号不匹配
4. 修复 #7 描述中提及 #8
- 实现 [#9]({issues.WEB}/issues/9) 新功能
"""
        self.assertEqual(issues.entries(text), {7: ("修复", ""), 9: ("实现", "")})

    def test_push_history(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(issues, "ROOT", Path(tmp)):
            path = Path(tmp) / issues.CHANGELOG
            path.parent.mkdir()
            issues.git("init", "-q", "-b", "main")
            issues.git("config", "user.name", "Test")
            issues.git("config", "user.email", "test@example.invalid")

            def commit(text):
                path.write_text(text, encoding="utf-8")
                issues.git("add", issues.CHANGELOG)
                issues.git("commit", "--no-gpg-sign", "-qm", "test")
                return issues.git("rev-parse", "HEAD")

            issues.git("commit", "--no-gpg-sign", "--allow-empty", "-qm", "start")
            start = issues.git("rev-parse", "HEAD")
            old = commit("1. 修复 #1 原有条目")
            self.assertEqual(issues.resolutions(start, old), {1: ("修复", old)})
            fix = commit("1. 修复 #1 改写\n2. 修复 #2 问题\n3. 修复 #3 随后撤回")
            feat = commit(f"1. 实现 #4 功能\n2. 修复 #2 润色\n3. 修复 #5@{old[:8]} 补记")
            self.assertEqual(issues.resolutions(old, feat), {
                2: ("修复", fix), 4: ("实现", feat), 5: ("修复", old[:8]),
            })
            self.assertEqual(issues.commit_id(old[:8], feat), old)
            edit = commit(path.read_text(encoding="utf-8").replace("功能", "新功能"))
            self.assertEqual(issues.resolutions(feat, edit), {})
            issues.git("switch", "-q", "-c", "unmerged", old)
            other = commit(f"1. 修复 #6@{feat} 来自未合入的分支")
            with self.assertRaises(subprocess.CalledProcessError):
                issues.commit_id(feat, other)

            typo = commit("1. 修复 #7@typo 错误的提交\n2. 修复 #8 问题")
            with (patch("sys.argv", ["changelog_issues.py", other, typo, "--apply"]),
                  patch("os.environ", dict(os.environ, GITHUB_TOKEN="mock")),
                  patch.object(issues, "complete") as complete,
                  patch("sys.stderr", new_callable=io.StringIO) as errors):
                self.assertEqual(issues.main(), 1)
                self.assertIn("#7", errors.getvalue())
                complete.assert_called_once_with(8, "修复", typo)
            corrected = commit(f"1. 修复 #7@{old[:8]} 更正提交\n2. 修复 #8 问题")
            self.assertEqual(issues.resolutions(typo, corrected), {7: ("修复", old[:8])})


class GitHubTest(unittest.TestCase):
    url = f"https://api.github.com/repos/{issues.REPO}/issues/123"
    issue = {"url": url, "state": "open"}
    closed = {"state": "closed", "state_reason": "completed"}
    sha = "abcdef12" * 5

    @patch.object(issues, "api")
    def test_comment_before_close(self, api):
        api.side_effect = [self.issue, [], {}, self.closed]
        issues.complete(123, "实现", self.sha)
        body = api.call_args_list[2].kwargs["body"]
        self.assertIn(f"[`abcdef12`]({issues.WEB}/commit/{self.sha}) 中实现", body)
        self.assertEqual(api.call_args_list, [
            call(self.url), call(f"{self.url}/comments?per_page=100&page=1"),
            call(f"{self.url}/comments", "POST", body=body), call(self.url, "PATCH", **self.closed),
        ])

    @patch.object(issues, "api")
    def test_no_close_when_comment_fails(self, api):
        api.side_effect = [self.issue, [], OSError("评论失败")]
        with self.assertRaises(OSError):
            issues.complete(123, "修复", self.sha)
        self.assertEqual(api.call_count, 3)

    @patch.object(issues, "api")
    def test_retry_after_comment(self, api):
        marker = f"<!-- changelog:{self.sha} -->"
        user = {"user": {"login": "someone"}, "body": marker}
        bot = {"user": {"login": "github-actions[bot]"}, "body": marker}
        api.side_effect = [self.issue, [user] * 100, [bot], self.closed]
        issues.complete(123, "修复", self.sha)
        self.assertEqual(api.call_args_list[2:], [
            call(f"{self.url}/comments?per_page=100&page=2"), call(self.url, "PATCH", **self.closed),
        ])

    @patch.object(issues, "api")
    def test_rerun_preserves_reopened_issue(self, api):
        comment = {"user": {"login": "github-actions[bot]"}, "body": f"<!-- changelog:{self.sha} -->"}
        api.side_effect = [self.issue | {"state_reason": "reopened"}, [comment]]
        issues.complete(123, "修复", self.sha)
        self.assertEqual(api.call_count, 2)

    def test_skip_closed_transferred_and_pull_requests(self):
        for change in (self.closed, {"url": "elsewhere"}, {"pull_request": {}}):
            with patch.object(issues, "api", return_value=self.issue | change) as api:
                issues.complete(123, "修复", self.sha)
                api.assert_called_once_with(self.url)
