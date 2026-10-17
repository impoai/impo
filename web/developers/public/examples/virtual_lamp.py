# Copyright (c) 2026 Impo. Licensed under the MIT License; see LICENSE.
"""A virtual lamp using the separately installed Impo Gadget SDK.

Run impo_connect.py first. No hardware, shell execution, or provider key needed.
"""
from __future__ import annotations

import argparse
import asyncio
import json
from pathlib import Path
import signal
import time

from impogadget import impo_api
from impogadget.link_client import DeviceDescription, LinkSession, Outcome
from impo_connect import DEFAULT_STATE, save_private, validate_url

COMMANDS = {
    "lamp.set": {"description": "Turn this virtual studio lamp on or off.",
                 "required": {"on": {"type": "boolean", "description": "Whether the lamp should be on."}}},
    "lamp.status": {"description": "Read this virtual studio lamp's current state.", "required": {}},
}


class Lamp:
    def __init__(self):
        self.on = False

    def run(self, command: str, params: dict, timeout_ms: int | None) -> dict:
        if command == "lamp.set":
            if set(params) != {"on"} or type(params["on"]) is not bool:
                return {"ok": False, "error": "Expected exactly one boolean parameter: on."}
            self.on = params["on"]
        elif command != "lamp.status":
            return {"ok": False, "error": "Unsupported command."}
        print("Lamp is " + ("on" if self.on else "off"), flush=True)
        return {"ok": True, "payload": {"on": self.on}}


async def serve(state: Path) -> None:
    path = state / "pairing.json"
    pairing = json.loads(path.read_text())
    root = validate_url(pairing["api_url_v2"])
    stop = asyncio.Event()
    loop = asyncio.get_running_loop()
    for sig in (signal.SIGINT, signal.SIGTERM):
        loop.add_signal_handler(sig, stop.set)
    lamp = Lamp()
    delay = 5
    while not stop.is_set():
        vms, status = await asyncio.to_thread(impo_api.fetch_vms_with_status, pairing["access_token"], root)
        if status == 401:
            tokens, status = await asyncio.to_thread(impo_api.refresh_device_token, pairing["refresh_token"], pairing["node_id"], root)
            if status in (401, 403):
                print("Connection revoked. Run setup again to reconnect.")
                return
            if tokens:
                pairing.update(tokens)
                pairing["access_token_saved_at"] = time.time()
                save_private(path, pairing)
                continue
        if vms:
            device = DeviceDescription(node_id=pairing["node_id"], display_name=pairing["display_name"], version="1.0.0", commands=COMMANDS)
            options = {}
            if root.startswith("http://"):
                # validate_url permits plaintext only on a local test gateway.
                from websockets.asyncio.client import connect
                async def local_connect(url, headers):
                    return await connect(url.replace("wss://", "ws://", 1), additional_headers=headers, max_size=None)
                options["connect"] = local_connect
            link = LinkSession(noise_host=pairing["noise_host"], vm_id=vms[0]["vm_id"], vm_auth_token=vms[0]["vm_auth_token"], device=device, run_command=lamp.run, **options)
            print("Connecting " + pairing["display_name"] + "…", flush=True)
            async def report_registration():
                while link.registered_at is None:
                    await asyncio.sleep(0.2)
                print("Registered. Ask Impo to turn the lamp on. Press Ctrl+C to stop.", flush=True)
            report = asyncio.create_task(report_registration())
            try:
                result = await link.run(stop)
                if result in (Outcome.UNPAIRED, Outcome.FORBIDDEN):
                    print("Connection removed or unavailable. Check your connections in Impo.")
                    return
                if result == Outcome.STOPPED:
                    return
                if link.registered_at:
                    delay = 5
            except (OSError, TimeoutError, ConnectionError):
                print("Connection interrupted. Reconnecting…", flush=True)
            finally:
                report.cancel()
                await asyncio.gather(report, return_exceptions=True)
        try:
            await asyncio.wait_for(stop.wait(), timeout=delay)
        except asyncio.TimeoutError:
            delay = min(30, delay * 2)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--state-dir", type=Path, default=DEFAULT_STATE)
    args = parser.parse_args()
    try:
        asyncio.run(serve(args.state_dir))
    except (FileNotFoundError, KeyError, ValueError):
        parser.exit(1, "Device credentials are missing or invalid. Run impo_connect.py first.\n")
