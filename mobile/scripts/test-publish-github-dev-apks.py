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
    return {"id": 17, "tag_name": f"gokul-android-dev-{m['build']}-{m['commit']}", "draft": draft, "prerelease": True,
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

    def publish(self, current=None, *, partial_upload=False):
        m = metadata()
        calls = []
        endpoint = f"repos/{publisher.REPO}/releases"

        def fake_run(*args):
            nonlocal current
            self.assertEqual(args[:2], ("gh", "api"))
            path = args[2]
            if path == endpoint and args[3:] and "--method" in args:
                calls.append("create")
                current = release(m, True)
                current["assets"] = []
            elif path.startswith(f"https://uploads.github.com/{endpoint}/17/assets?name="):
                filename = path.split("=", 1)[1]
                self.assertEqual(args[-1], f"{tmp}/{filename}")
                calls.append(filename)
                if not partial_upload or filename == publisher.names("staff"):
                    current["assets"].extend(a for a in release(m)["assets"] if a["name"] == filename)
            elif path == f"{endpoint}/17":
                if "--method" in args:
                    calls.append("publish")
                    current["draft"] = False
            else:
                self.fail(f"Unexpected API call: {args}")
            return json.dumps(current)

        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.object(publisher, "inspect_apks", return_value=m),
            # Deliberately never rediscover the new draft from a list during publication.
            patch.object(publisher, "releases", return_value=[current] if current else []) as history,
            patch.object(publisher, "run", side_effect=fake_run),
            patch.object(publisher.sys, "argv", ["publisher", tmp]),
            patch.dict(publisher.os.environ, {"GITHUB_REPOSITORY": publisher.REPO,
                "GITHUB_REF": "refs/heads/dev", "GITHUB_EVENT_NAME": "push",
                "GITHUB_SHA": m["commit"], "ANDROID_HOME": tmp}),
        ):
            if partial_upload:
                with self.assertRaises(ValueError):
                    publisher.main()
                self.assertTrue(current["draft"])
            else:
                publisher.main()
            history.assert_called_once()
        return current, calls

    def test_publish_uses_create_response_id_even_when_listing_lags(self):
        published, calls = self.publish()
        self.assertEqual(calls, ["create", "app-staff-dev.apk", "app-rider-dev.apk", "publish"])
        self.assertFalse(published["draft"])
        _, retry_calls = self.publish(published)
        self.assertEqual(retry_calls, [])

    def test_resume_draft_uploads_only_missing_asset(self):
        draft = release(metadata(), True)
        draft["assets"] = draft["assets"][:1]
        _, calls = self.publish(draft)
        self.assertEqual(calls, ["app-rider-dev.apk", "publish"])

    def test_partial_upload_never_publishes(self):
        _, calls = self.publish(partial_upload=True)
        self.assertEqual(calls, ["create", "app-staff-dev.apk", "app-rider-dev.apk"])

    def test_unexpected_release_id_fails_with_a_diagnostic(self):
        response = release(metadata(), True)
        with patch.object(publisher, "run", return_value=json.dumps(response)):
            with self.assertRaisesRegex(ValueError, "unexpected release"):
                publisher.release_by_id(99, response["tag_name"])


if __name__ == "__main__":
    unittest.main()
