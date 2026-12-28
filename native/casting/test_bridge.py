import asyncio
import contextlib
import io
import json
import subprocess
import sys
import unittest
from pathlib import Path
from unittest.mock import AsyncMock
from types import SimpleNamespace

from bridge import RequestError, Sender, safe_error, validate_media, validate_position, validate_volume, validate_hosts


class ValidationTests(unittest.TestCase):
    def test_media_preserves_start_and_type(self):
        media = validate_media({"url": "https://example.invalid/video.mp4", "mimeType": "video/mp4", "startPositionMs": 12345})
        self.assertEqual(media["startPositionMs"], 12345)
        self.assertEqual(media["mimeType"], "video/mp4")

    def test_rejects_credentials_headers_and_invalid_urls(self):
        for url in ("file:///secret", "http://example.invalid/v", "https://user:password@host/v", "https://", "https://[bad", "https://host:bad/v", "https://host/\nsecret"):
            with self.subTest(url=url), self.assertRaises(RequestError):
                validate_media({"url": url})
        with self.assertRaises(RequestError):
            validate_media({"url": "https://example.invalid/v", "headers": {"Authorization": "secret"}})

    def test_rejects_non_finite_and_negative_positions(self):
        for value in (-1, float("nan"), float("inf"), True, "10"):
            with self.subTest(value=value), self.assertRaises(RequestError):
                validate_position(value)
        with self.assertRaises(RequestError):
            validate_volume(1.01)

    def test_local_http_requires_literal_private_address(self):
        self.assertEqual(validate_media({"url": "http://10.0.2.2:8888/silent.mp4"})["url"], "http://10.0.2.2:8888/silent.mp4")
        for url in ("http://8.8.8.8/v", "http://localhost/v", "http://10.0.0.1.example.org/v", "http://10.0.0.1@evil.org/v"):
            with self.subTest(url=url), self.assertRaises(RequestError):
                validate_media({"url": url})
        self.assertEqual(validate_hosts(["127.0.0.1"]), ["127.0.0.1"])
        with self.assertRaises(RequestError):
            validate_hosts(["example.org"])

    def test_error_text_cannot_expose_url_or_pairing_secrets(self):
        self.assertNotIn("secret", safe_error(RuntimeError("https://host/secret?pin=1234")))

    def test_pipe_contract_rejects_bad_request_and_recovers(self):
        commands = [[], {"id": 2, "action": "not-real"}, {"id": 3, "action": "hello"}, {"action": "shutdown"}]
        process = subprocess.run([sys.executable, str(Path(__file__).with_name("bridge.py"))],
                                 input="".join(json.dumps(x) + "\n" for x in commands), text=True, capture_output=True, timeout=15)
        self.assertEqual(process.returncode, 0, process.stderr)
        replies = [json.loads(line) for line in process.stdout.splitlines()]
        self.assertFalse(replies[0]["ok"])
        self.assertFalse(replies[1]["ok"])
        self.assertEqual(replies[2]["protocolVersion"], 1)
        self.assertEqual(replies[2]["id"], 3)


class SessionTests(unittest.IsolatedAsyncioTestCase):
    async def test_preexisting_cast_media_does_not_confirm_our_transfer(self):
        sender = Sender()
        sender.loaded = True
        sender.expected_url = "https://example.invalid/new.mp4"
        status = SimpleNamespace(content_id="https://example.invalid/old.mp4", player_state="PLAYING", adjusted_current_time=12, duration=120)
        sender.cast = SimpleNamespace(media_controller=SimpleNamespace(status=status), socket_client=SimpleNamespace(is_connected=True))
        self.assertFalse((await sender.status())["playingOurMedia"])
        status.content_id = sender.expected_url
        self.assertTrue((await sender.status())["playingOurMedia"])
        sender.cast.socket_client.is_connected = False
        self.assertFalse((await sender.status())["playingOurMedia"])

    async def test_airplay_unrelated_title_does_not_pause_local_playback(self):
        from pyatv.const import DeviceState
        sender = Sender()
        sender.loaded = True
        sender.expected_url = "https://example.invalid/new.mp4"
        playing = SimpleNamespace(content_identifier="other", title="Rooster TV", device_state=DeviceState.Playing, position=1, total_time=100)
        sender.air = SimpleNamespace(metadata=SimpleNamespace(playing=AsyncMock(return_value=playing)))
        self.assertFalse((await sender.status())["playingOurMedia"])
        playing.content_identifier = None
        self.assertFalse((await sender.status())["playingOurMedia"])
        playing.content_identifier = sender.expected_url
        self.assertTrue((await sender.status())["playingOurMedia"])

    async def test_load_requires_connected_receiver(self):
        with self.assertRaises(RequestError):
            await Sender().load({"url": "https://example.invalid/v"})

    async def test_pairing_requires_explicit_selection(self):
        with self.assertRaises(RequestError):
            await Sender().finish_pairing("1234")

    async def test_disconnect_is_idempotent(self):
        sender = Sender()
        await sender.disconnect()
        await sender.disconnect()
        self.assertEqual(await sender.status(), {"connected": False, "state": "disconnected"})


if __name__ == "__main__":
    unittest.main()
