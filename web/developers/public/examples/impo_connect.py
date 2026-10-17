# Copyright (c) 2026 Impo. Licensed under the MIT License; see LICENSE.
"""Enroll a Gadget SDK installation through the self-service developer API.

Python 3.11+, standard library only. Never prints or persists the project key.
"""
from __future__ import annotations

import argparse
from datetime import datetime
import getpass
import json
import os
from pathlib import Path
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

DEFAULT_STATE = Path.home() / ".local" / "state" / "impo-gadget"


class APIError(Exception):
    def __init__(self, status: int, message: str):
        super().__init__(message)
        self.status = status


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def validate_url(value: str) -> str:
    parsed = urllib.parse.urlsplit(value)
    local = parsed.hostname in {"127.0.0.1", "localhost", "::1"}
    if not parsed.hostname or parsed.username or parsed.password or parsed.query or parsed.fragment or not (
        parsed.scheme == "https" or (local and parsed.scheme == "http")
    ):
        raise ValueError("Use an HTTPS API URL (HTTP is allowed only on localhost).")
    return value.rstrip("/")


def request(api: str, path: str, token: str, body: dict) -> tuple[int, dict, int]:
    req = urllib.request.Request(
        api + path, method="POST", data=json.dumps(body).encode(),
        headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"},
    )
    try:
        with urllib.request.build_opener(NoRedirect).open(req, timeout=20) as response:
            value = json.loads(response.read(1024 * 1024))
            delay = int(response.headers.get("Retry-After", "10"))
            return response.status, value, max(10, delay)
    except urllib.error.HTTPError as error:
        # Do not print a response body, URL, or request containing credentials.
        messages = {400: "Invalid setup request.", 401: "Invalid or revoked credential.",
                    403: "The user declined this connection.", 409: "Conflicting setup request.",
                    410: "This setup expired or was revoked. Run setup again.",
                    503: "The gateway is temporarily unavailable."}
        raise APIError(error.code, messages.get(error.code, f"Setup failed (HTTP {error.code}).")) from None
    except (urllib.error.URLError, TimeoutError, OSError):
        raise APIError(503, "Could not reach Impo. Check your connection.") from None


def save_private(path: Path, value: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    fd, temporary = tempfile.mkstemp(prefix=".impo-", dir=path.parent)
    try:
        with os.fdopen(fd, "w") as output:
            json.dump(value, output, indent=2)
            output.write("\n")
            output.flush()
            os.fsync(output.fileno())
        os.replace(temporary, path)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)


def enroll(api: str, token: str, name: str, state: Path, *, call=request, sleep=time.sleep, now=time.time, show=print) -> dict:
    body = {"requestId": str(uuid.uuid4()), "name": name}
    for attempt in range(3):
        try:
            _, authorization, _ = call(api, "/device-authorizations", token, body)
            break
        except APIError as error:
            if error.status != 503 or attempt == 2:
                raise
            sleep(10)
    show("Open this link and confirm the code:")
    show(authorization["verificationURI"])
    show("Code: " + authorization["userCode"])
    deadline = min(now() + 600, datetime.fromisoformat(authorization["expiresAt"].replace("Z", "+00:00")).timestamp())
    interval = max(10, int(authorization["interval"]))
    while now() < deadline:
        sleep(min(interval, max(0, deadline - now())))
        if now() >= deadline:
            break
        try:
            status, response, retry_after = call(api, "/device-token", authorization["deviceCode"], {})
        except APIError as error:
            if error.status == 503:
                continue
            raise
        if status == 202:
            interval = max(interval, retry_after)
            continue
        if status != 200 or response.get("status") != "paired":
            raise ValueError("Unexpected setup response.")
        pairing = response["pairing"]
        if not all(isinstance(pairing.get(key), str) and pairing[key] for key in ("access_token", "refresh_token", "api_url_v2", "noise_host")):
            raise ValueError("Incomplete device credentials.")
        validate_url(pairing["api_url_v2"])
        pairing.update({"node_id": "impo-" + str(uuid.uuid4()), "display_name": name})
        save_private(state / "pairing.json", pairing)
        show("Connected. Device credentials saved to " + str(state / "pairing.json"))
        return pairing
    raise APIError(410, "Setup expired. Run setup again when you are ready to approve it.")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--api", default="https://impo.ai/api/v1/developers")
    parser.add_argument("--name", default="Studio lamp")
    parser.add_argument("--state-dir", type=Path, default=DEFAULT_STATE)
    parser.add_argument("--replace", action="store_true", help="Replace local credentials; this does not revoke the previous connection.")
    args = parser.parse_args()
    if not args.name.strip() or len(args.name) > 80:
        parser.error("Use a device name of 1 to 80 characters.")
    if (args.state_dir / "pairing.json").exists() and not args.replace:
        parser.error("This directory is already paired. Use a different --state-dir or disconnect the old device and pass --replace.")
    try:
        api = validate_url(args.api)
        token = os.environ.get("IMPO_API_KEY") or getpass.getpass("Project API key: ")
        if not token.startswith("impo_dev_"):
            raise ValueError("Enter a project API key from the developer console.")
        enroll(api, token, args.name.strip(), args.state_dir)
    except (APIError, ValueError, KeyError) as error:
        parser.exit(1, str(error) + "\n")
    except KeyboardInterrupt:
        parser.exit(130, "Setup cancelled.\n")


if __name__ == "__main__":
    main()
