import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "public" / "examples" / "impo_connect.py"
spec = importlib.util.spec_from_file_location("impo_connect", SOURCE)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class EnrollmentTests(unittest.TestCase):
    def test_setup_retries_stably_polls_and_stores_only_device_credentials(self):
        now = [0]
        calls, output = [], []
        pairing = {"access_token": "device-access", "refresh_token": "device-refresh", "api_url_v2": "https://gateway.test", "noise_host": "gateway.test"}
        def request(api, path, token, body):
            calls.append((path, token, body))
            if len(calls) == 1:
                raise module.APIError(503, "Lost response")
            if path == "/device-authorizations":
                return 201, {"verificationURI": "https://impo.test/connect?code=ABCD", "userCode": "ABCD", "deviceCode": "temporary-secret", "expiresAt": "1970-01-01T00:10:00Z", "interval": 10}, 10
            if len(calls) == 3:
                return 202, {"status": "pending"}, 30
            return 200, {"status": "paired", "pairing": pairing}, 10
        with tempfile.TemporaryDirectory() as directory:
            state = Path(directory)
            module.enroll("https://impo.test", "project-secret", "Lamp", state, call=request, now=lambda: now[0], sleep=lambda delay: now.__setitem__(0, now[0] + delay), show=output.append)
            self.assertEqual(calls[0][2], calls[1][2])
            self.assertEqual(calls[2][1], "temporary-secret")
            self.assertEqual(now[0], 50)
            file = state / "pairing.json"
            self.assertEqual(file.stat().st_mode & 0o777, 0o600)
            self.assertNotIn("project-secret", file.read_text())
            self.assertNotIn("temporary-secret", file.read_text())
            self.assertNotIn("secret", "\n".join(output))
            self.assertEqual(json.loads(file.read_text())["display_name"], "Lamp")

    def test_unsafe_urls_and_redirects_are_rejected(self):
        for url in ["http://example.com", "https://user:password@example.com", "file:///etc/passwd", "https://example.com?key=secret"]:
            with self.assertRaises(ValueError):
                module.validate_url(url)
        self.assertEqual(module.validate_url("http://127.0.0.1:3042/"), "http://127.0.0.1:3042")
        self.assertIsNone(module.NoRedirect().redirect_request(None, None, 302, "", {}, "https://foreign.test"))

    def test_atomic_save_does_not_follow_an_existing_file_symlink(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            target = root / "unrelated"
            target.write_text("unchanged")
            path = root / "pairing.json"
            os.symlink(target, path)
            module.save_private(path, {"access_token": "secret"})
            self.assertEqual(target.read_text(), "unchanged")
            self.assertFalse(path.is_symlink())


if __name__ == "__main__":
    unittest.main()
