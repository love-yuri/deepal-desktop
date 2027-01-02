"""用临时 Git 仓库和模拟的 GitHub HTTP 响应检查发布流程，不访问网络。"""

import io
import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from tools import release


class NotesTest(unittest.TestCase):
    def test_next_version(self):
        self.assertEqual(release.next_version("1.0"), "1.1")
        self.assertEqual(release.next_version("1.9"), "2.0")
        self.assertEqual(release.next_version("9.9"), "10.0")

    @patch.object(release, "git")
    def test_first_version_and_remote_tags(self, git):
        git.return_value = ""
        self.assertFalse(release.check_version("1.0", "head"))
        git.return_value = "old refs/tags/9.9\ntag refs/tags/10.0\nhead refs/tags/10.0^{}"
        self.assertTrue(release.check_version("10.0", "head"))
        self.assertFalse(release.check_version("10.1", "new"))
        with self.assertRaises(ValueError):
            release.check_version("10.0", "other")

    def test_release_notes(self):
        version, body = release.changelog(
            "# 更新日志\n<!--\n## 8.8\n1. 修复 #123 示例\n-->\n## 1.1\n"
            "### features\n1. 实现 #8 返回三分屏\n"
            "### bug fix\n1. 修复 #2 同意按钮\n2. 修复 #5@cbe7893 设置页\n"
            "3. 相关 [#9](https://github.com/a/b/issues/9) 和 `#10`\n## 1.0\n旧版本\n"
        )
        notes = release.release_notes("a/b", version, body)
        for number in (2, 5, 8, 9):
            self.assertEqual(notes.count(f"[#{number}](https://github.com/a/b/issues/{number})"), 1)
        for name in release.ARTIFACTS:
            self.assertIn(f"https://github.com/a/b/releases/download/1.1/{name}", notes)
        self.assertIn("`#10`", notes)
        for omitted in ("@cbe7893", "#123", "旧版本"):
            self.assertNotIn(omitted, notes)

    def test_empty_or_invalid_version(self):
        for text in ("# 更新日志", "## 1.10\n1. 无效", "## 1.1\n### features\n\n## 1.0\n1. 旧记录"):
            with self.subTest(text=text), self.assertRaises(ValueError):
                release.changelog(text)


class PublishTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        repo = root / "project"
        self.remote = root / "origin.git"
        repo.mkdir()
        self.log = repo / "更新日志.md"
        self.log.write_text("# 更新日志\n\n## 1.9\n\n### bug fix\n\n1. 修复 #5@cbe7893 设置页\n", encoding="utf-8")
        self.out = root / "artifacts"
        self.out.mkdir()
        self.release = None
        self.uploads = []
        self.fail_upload = None

        def build(notes):
            self.assertIn("[#5](https://github.com/a/b/issues/5)", notes)
            for name in release.ARTIFACTS:
                (self.out / name).write_bytes(name.encode())

        self.enter(patch.multiple(release, ROOT=repo, RELEASE=self.out, CHANGELOG=self.log))
        self.enter(patch.object(release, "repository", return_value="a/b"))
        self.enter(patch.object(release, "github_token", return_value="mock"))
        self.build = self.enter(patch.object(release, "build", side_effect=build))
        self.enter(patch.object(release.urllib.request, "urlopen", side_effect=self.respond))
        self.enter(patch("sys.argv", ["release.py"]))
        self.enter(patch("sys.stdout", new_callable=io.StringIO))

        git = release.git
        git("init", "-q", "-b", "main")
        git("config", "user.name", "Test")
        git("config", "user.email", "test@example.invalid")
        git("config", "tag.gpgSign", "false")
        git("init", "--bare", "-q", str(self.remote))
        git("remote", "add", "origin", str(self.remote))
        git("commit", "--no-gpg-sign", "--allow-empty", "-qm", "old")
        git("tag", "1.8")
        git("push", "-q", "origin", "main", "refs/tags/1.8")
        git("add", self.log.name)
        git("commit", "--no-gpg-sign", "-qm", "new")
        self.head = git("rev-parse", "HEAD")

    def enter(self, context):
        value = context.start()
        self.addCleanup(context.stop)
        return value

    def respond(self, request, timeout):
        method = request.get_method()
        if method == "GET":
            result = [self.release] if self.release else []
        elif request.host == "uploads.github.com":
            self.assertTrue(self.release["draft"])
            name = request.full_url.split("?name=")[1]
            if self.fail_upload == name:
                raise OSError("上传中断")
            self.uploads.append(name)
            content = request.data.read()
            self.assertEqual(content, name.encode())
            self.assertEqual(int(request.get_header("Content-length")), len(content))
            result = dict(name=name, state="uploaded", size=len(content), digest=release.sha256(self.out / name))
            self.release["assets"].append(result)
        elif method == "POST":
            for ref in ("refs/heads/main", "refs/tags/1.9"):
                self.assertEqual(release.git("-C", str(self.remote), "rev-parse", ref), self.head)
            self.release = dict(id=42, assets=[], **json.loads(request.data))
            self.assertTrue(self.release["draft"])
            self.assertEqual(self.release["target_commitish"], self.head)
            result = self.release
        else:
            self.assertEqual(method, "PATCH")
            self.assertEqual(set(self.uploads), set(release.ARTIFACTS))
            self.release.update(json.loads(request.data), html_url="https://github.com/a/b/releases/tag/1.9")
            result = self.release
        response = io.BytesIO(json.dumps(result).encode())
        response.status = 200
        return response

    def test_push_upload_resume_and_rollover(self):
        original = self.log.read_bytes()
        self.fail_upload = release.STANDALONE
        with self.assertRaisesRegex(OSError, "上传中断"):
            release.main()
        self.assertTrue(self.release["draft"])
        self.assertEqual(self.log.read_bytes(), original)
        self.fail_upload = None
        release.main()
        self.assertEqual(self.uploads, list(release.ARTIFACTS))
        self.assertFalse(self.release["draft"])
        self.assertNotIn("deepal-release:", self.release["body"])
        log = self.log.read_text(encoding="utf-8")
        self.assertIn("## 2.0\n\n### features\n\n### changes\n\n### bug fix\n\n## 1.9", log)
        self.assertEqual(release.git("rev-parse", "HEAD"), self.head)
        self.assertNotIn("## 2.0", release.git("show", f"1.9:{self.log.name}"))

    def test_build_failure_does_not_tag_or_publish(self):
        self.build.side_effect = RuntimeError("构建失败")
        with self.assertRaisesRegex(RuntimeError, "构建失败"):
            release.main()
        self.assertEqual(release.git("tag"), "1.8")
        self.assertIsNone(self.release)

    def test_wrong_digest_keeps_draft_and_current_version(self):
        with patch.object(release, "sha256", side_effect=["local", "remote"]):
            with self.assertRaisesRegex(RuntimeError, "附件校验失败"):
                release.main()
        self.assertTrue(self.release["draft"])
        self.assertNotIn("## 2.0", self.log.read_text(encoding="utf-8"))

    def test_unrelated_draft_is_not_overwritten(self):
        self.release = dict(tag_name="1.9", draft=True, body="手工创建的草稿")
        with self.assertRaisesRegex(RuntimeError, "其他来源"):
            release.main()
        self.build.assert_not_called()
        self.assertEqual(release.git("tag"), "1.8")
        self.assertEqual(self.uploads, [])

    def test_push_failure_does_not_publish(self):
        with patch.object(release, "push", side_effect=subprocess.CalledProcessError(1, "git push")):
            with self.assertRaises(subprocess.CalledProcessError):
                release.main()
        self.assertIsNone(self.release)
        self.assertNotIn("## 2.0", self.log.read_text(encoding="utf-8"))
