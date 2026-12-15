"""Offline tests for immutable GitHub release publication and signer/upgrade continuity."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("publisher", Path(__file__).with_name("publish-github-dev-apks.py"))
publisher = importlib.util.module_from_spec(spec)
spec.loader.exec_module(publisher)


def metadata(build=1000001, commit="a" * 40, signer="c" * 64):
    return {"build": build, "version": "0.4.0-dev", "commit": commit, "signerSha256": signer,
            "apps": {role: {"bytes": 120, "sha256": "b" * 64} for role in publisher.ROLES}}


def release(m, draft=False):
    return {"tag_name": f"gokul-android-dev-{m['build']}-{m['commit']}", "draft": draft, "prerelease": True,
            "body": json.dumps(m), "assets": [{"name": publisher.names(role), "size": m["apps"][role]["bytes"], "state": "uploaded", "digest": "sha256:" + m["apps"][role]["sha256"]} for role in publisher.ROLES]}


class PublisherTest(unittest.TestCase):
    def test_actual_apk_inspection_checks_package_version_and_single_cert(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            for role in publisher.ROLES:
                (directory / publisher.names(role)).write_bytes(role.encode())
            def fake_run(*args):
                role = "staff" if "staff" in args[-1] else "rider"
                if args[1] == "dump":
                    return f"package: name='in.gokulsweets.{role}.dev' versionCode='1000001' versionName='0.4.0-dev'"
                return "Signer #1 certificate SHA-256 digest: " + "c" * 64
            with patch.object(publisher, "run", side_effect=fake_run):
                result = publisher.inspect_apks(directory, directory,"a"*40)
                self.assertEqual(result["build"],1000001)
                self.assertEqual(result["signerSha256"],"c"*64)
                self.assertEqual(result["apps"]["rider"]["bytes"],5)
            def changed_signer(*args):
                if args[1] == "dump":
                    return fake_run(*args)
                return "Signer #1 certificate SHA-256 digest: " + ("c" if "staff" in args[-1] else "f") * 64
            with patch.object(publisher, "run", side_effect=changed_signer):
                with self.assertRaises(ValueError):
                    publisher.inspect_apks(directory,directory,"a"*40)

    def test_monotonic_same_signer_and_no_overwrite(self):
        old = release(metadata())
        self.assertEqual(publisher.plan([old], metadata())[0], "published")
        self.assertEqual(publisher.plan([old], metadata(1000002, "d" * 40))[0], "new")
        for invalid in [metadata(1000000), metadata(1000001, "d" * 40), metadata(1000002, signer="f" * 64)]:
            with self.assertRaises(ValueError):
                publisher.plan([old], invalid)

    def test_withdrawn_historical_assets_allow_new_release_but_not_same_build_retry(self):
        old = release(metadata())
        old["assets"] = old["assets"][:1]
        next_build = metadata(1000002, "d" * 40)
        self.assertEqual(publisher.plan([old], next_build)[0], "new")
        with self.assertRaises(ValueError):
            publisher.plan([old], metadata())
        old["assets"] = []
        self.assertEqual(publisher.plan([old], next_build)[0], "new")
        for invalid in [metadata(1000000), metadata(1000001, "d" * 40),
                        metadata(1000002, signer="f" * 64)]:
            with self.assertRaises(ValueError):
                publisher.plan([old], invalid)

    def test_withdrawn_history_must_still_have_valid_signer_and_tag(self):
        for key, value in [("signerSha256", None), ("build", 99), ("commit", "invalid")]:
            old = release(metadata())
            old["assets"] = []
            body = json.loads(old["body"])
            body[key] = value
            old["body"] = json.dumps(body)
            with self.assertRaises(ValueError):
                publisher.plan([old], metadata(1000002, "d" * 40))

    def test_conflicting_draft_and_invalid_asset(self):
        m = metadata()
        self.assertEqual(publisher.plan([release(m, True)], m)[0], "draft")
        invalid = release(m, True)
        invalid["body"] = json.dumps(metadata(signer="f" * 64))
        with self.assertRaises(ValueError):
            publisher.plan([invalid], m)
        for bad in ["digest", "state", "size"]:
            r = release(m)
            r["assets"][0][bad] = None
            with self.assertRaises(ValueError):
                publisher.read_release(r)

    def test_publish_last_and_retry_no_mutation(self):
        m = metadata()
        current = []
        calls = []
        def fake_gh(*args):
            calls.append(args)
            if args[:2] == ("release", "create"):
                current.append(release(m, True)); current[0]["assets"] = []
            if args[:2] == ("release", "upload"):
                current[0]["assets"] = release(m, True)["assets"]
            if args[:2] == ("release", "edit"):
                current[0]["draft"] = False
        with tempfile.TemporaryDirectory() as tmp, patch.object(publisher, "inspect_apks", return_value=m), patch.object(publisher, "releases", side_effect=lambda: current), patch.object(publisher, "gh", side_effect=fake_gh), patch.object(publisher.sys, "argv", ["publisher", tmp]), patch.dict(publisher.os.environ, {"GITHUB_REPOSITORY": publisher.REPO, "GITHUB_REF": "refs/heads/dev", "GITHUB_EVENT_NAME":"push", "GITHUB_SHA": m["commit"], "ANDROID_HOME": tmp}):
            publisher.main()
            self.assertEqual([c[1] for c in calls], ["create", "upload", "edit"])
            publisher.main()
            self.assertEqual(len(calls), 3)

    def test_partial_upload_never_publishes(self):
        m = metadata()
        current = []
        calls = []
        def fake_gh(*args):
            calls.append(args[1])
            if args[1] == "create":
                current.append(release(m, True)); current[0]["assets"] = []
            elif args[1] == "upload":
                current[0]["assets"] = release(m, True)["assets"][:1]
        with tempfile.TemporaryDirectory() as tmp, patch.object(publisher, "inspect_apks", return_value=m), patch.object(publisher, "releases", side_effect=lambda: current), patch.object(publisher, "gh", side_effect=fake_gh), patch.object(publisher.sys, "argv", ["publisher", tmp]), patch.dict(publisher.os.environ, {"GITHUB_REPOSITORY": publisher.REPO, "GITHUB_REF": "refs/heads/dev", "GITHUB_EVENT_NAME":"push", "GITHUB_SHA": m["commit"], "ANDROID_HOME": tmp}):
            with self.assertRaises(ValueError):
                publisher.main()
            self.assertEqual(calls, ["create", "upload"])
            self.assertTrue(current[0]["draft"])


if __name__ == "__main__":
    unittest.main()
