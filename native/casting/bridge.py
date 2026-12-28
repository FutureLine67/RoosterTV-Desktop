"""RoosterTV native sender worker. Private JSON lines over inherited pipes only.

Protocol implementations, discovery and authentication belong to PyChromecast
and pyatv. Credentials stay in library objects in this process and are never
returned to the UI, written to logs, or persisted. Pair again after app exit.
"""
from __future__ import annotations

import asyncio
import contextlib
import json
import ipaddress
import logging
import math
import sys
from urllib.parse import urlsplit

PROTOCOL_VERSION = 1
MAX_LINE = 16384


class RequestError(Exception):
    pass


def validate_media(raw: dict) -> dict:
    url = raw.get("url", "")
    if not isinstance(url, str) or len(url) > 2048 or any(c.isspace() or ord(c) < 32 for c in url):
        raise RequestError("Invalid media address.")
    try:
        parsed = urlsplit(url)
        local_http = parsed.scheme == "http" and is_local_address(parsed.hostname)
        valid = (parsed.scheme == "https" or local_http) and parsed.hostname and not parsed.username and not parsed.password
        _ = parsed.port
    except ValueError:
        valid = False
    if not valid:
        raise RequestError("Use HTTPS, or HTTP on a private local-network address, without embedded credentials.")
    if raw.get("headers"):
        raise RequestError("This stream needs headers that the receiver cannot use.")
    position = raw.get("startPositionMs", 0)
    if isinstance(position, bool) or not isinstance(position, (float, int)) or not math.isfinite(position) or position < 0:
        raise RequestError("Invalid playback position.")
    title = str(raw.get("title", "Rooster TV"))[:256]
    mime = raw.get("mimeType", "video/mp4")
    if mime not in ("video/mp4", "video/webm", "audio/mpeg", "application/x-mpegurl", "application/vnd.apple.mpegurl"):
        raise RequestError("Unsupported media type.")
    return {"url": url, "title": title, "mimeType": mime, "isLive": bool(raw.get("isLive")), "startPositionMs": position}


def emit(value: dict) -> None:
    print(json.dumps(value, separators=(",", ":"), ensure_ascii=True), flush=True)


def is_local_address(value):
    try:
        address = ipaddress.ip_address(value)
        if address.version == 4:
            return any(address in ipaddress.ip_network(network) for network in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8"))
        return False  # Scoped IPv6 addressing is not exposed by this desktop picker yet.
    except (ValueError, TypeError):
        return False


def validate_hosts(hosts):
    if hosts is None:
        return None
    if not isinstance(hosts, list) or len(hosts) > 4 or any(not isinstance(host, str) or not is_local_address(host) for host in hosts):
        raise RequestError("Enter a numeric private-network receiver address.")
    return hosts


def safe_error(error: Exception) -> str:
    if isinstance(error, RequestError):
        return str(error)
    if isinstance(error, (TimeoutError, asyncio.TimeoutError)):
        return "The receiver did not respond in time. Check that it is on the same network."
    # Third-party exception text can include a media URL, PIN or credentials.
    return "The receiver could not complete this operation (" + type(error).__name__ + ")."


class Sender:
    def __init__(self):
        self.cast_devices = {}
        self.air_devices = {}
        self.browser = None
        self.cast = None
        self.air = None
        self.pairing = None
        self.pair_device = None
        self.stream_task = None
        self.protocol = None
        self.device_name = None
        self.loaded = False
        self.expected_url = None

    async def discover(self, protocol, hosts=None):
        if protocol == "cast":
            import pychromecast
            if self.browser is not None:
                await asyncio.to_thread(self.browser.stop_discovery)
            casts, self.browser = await asyncio.to_thread(pychromecast.get_chromecasts, timeout=7, known_hosts=validate_hosts(hosts))
            # Discovery creates connections. Close superseded non-active handles.
            old = list(self.cast_devices.values())
            self.cast_devices = {str(c.uuid): c for c in casts}
            for cast in old:
                if cast is not self.cast:
                    with contextlib.suppress(Exception):
                        await asyncio.to_thread(cast.disconnect)
            return {"devices": [{"id": str(c.uuid), "name": c.cast_info.friendly_name or "Chromecast"} for c in casts]}
        if protocol == "airplay":
            import pyatv
            from pyatv.const import Protocol
            devices = await pyatv.scan(asyncio.get_running_loop(), timeout=7, protocol=Protocol.AirPlay)
            self.air_devices = {str(c.identifier or c.address): c for c in devices}
            return {"devices": [{"id": key, "name": c.name} for key, c in self.air_devices.items()]}
        raise RequestError("Unknown casting protocol.")

    async def connect(self, protocol, device_id):
        if protocol == "cast":
            import pychromecast
            cast = self.cast_devices.get(device_id)
            if cast is None:
                raise RequestError("Refresh the device list and select a receiver.")
            info = cast.cast_info
            await self.disconnect()
            cast = await asyncio.to_thread(pychromecast.get_chromecast_from_cast_info, info, self.browser.zc, timeout=10)
            await asyncio.to_thread(cast.wait, timeout=12)
            self.cast = cast
            self.protocol = protocol
            self.device_name = cast.cast_info.friendly_name
            return {"connected": True, "name": self.device_name}
        if protocol == "airplay":
            import pyatv
            from pyatv.const import PairingRequirement, Protocol
            config = self.air_devices.get(device_id)
            if config is None:
                raise RequestError("Refresh the device list and select a receiver.")
            await self.disconnect()
            service = config.get_service(Protocol.AirPlay)
            if service is None:
                raise RequestError("This device has no AirPlay service.")
            if not service.credentials and service.pairing in (PairingRequirement.Mandatory, PairingRequirement.Optional):
                self.pairing = await pyatv.pair(config, Protocol.AirPlay, asyncio.get_running_loop())
                self.pair_device = config
                await self.pairing.begin()
                if not self.pairing.device_provides_pin:
                    # Library requires the user to enter this code on the receiver.
                    import secrets
                    pin = secrets.randbelow(9000) + 1000
                    self.pairing.pin(pin)
                    return {"pairing": True, "displayPin": str(pin), "name": config.name}
                return {"pairing": True, "name": config.name}
            return await self._connect_air(config)
        raise RequestError("Unknown casting protocol.")

    async def finish_pairing(self, pin):
        if self.pairing is None or self.pair_device is None:
            raise RequestError("Start pairing by selecting a device first.")
        pairing, config = self.pairing, self.pair_device
        if pairing.device_provides_pin:
            if not isinstance(pin, str) or not pin.isascii() or not pin.isdigit() or len(pin) not in (4, 6):
                raise RequestError("Enter the PIN shown on the receiver.")
            pairing.pin(int(pin))
        try:
            await pairing.finish()
            if not pairing.has_paired:
                raise RequestError("Pairing was not accepted. Select the device to try again.")
        finally:
            await pairing.close()
            self.pairing = None
            self.pair_device = None
        return await self._connect_air(config)

    async def _connect_air(self, config):
        import pyatv
        from pyatv.const import Protocol
        self.air = await pyatv.connect(config, asyncio.get_running_loop(), protocol=Protocol.AirPlay)
        self.protocol = "airplay"
        self.device_name = config.name
        return {"connected": True, "name": self.device_name}

    async def load(self, raw):
        media = validate_media(raw)
        if self.cast is None and self.air is None:
            raise RequestError("Connect to a receiver first.")
        self.loaded = False
        self.expected_url = media["url"]
        if self.cast:
            await asyncio.to_thread(
                self.cast.media_controller.play_media,
                media["url"], media["mimeType"], title=media["title"],
                current_time=0 if media["isLive"] else media["startPositionMs"] / 1000,
                stream_type="LIVE" if media["isLive"] else "BUFFERED",
            )
            self.loaded = True
        else:
            if self.stream_task:
                self.stream_task.cancel()
                with contextlib.suppress(asyncio.CancelledError, Exception):
                    await self.stream_task
            self.stream_task = asyncio.create_task(self._stream_air(media))
        return {"loading": True}

    async def _stream_air(self, media):
        try:
            # pyatv owns the authenticated AirPlay session. The start position is
            # seconds, as defined by its public stream_file API.
            self.loaded = True
            from pyatv.interface import MediaMetadata
            await self.air.stream.stream_file(media["url"], metadata=MediaMetadata(title=media["title"]),
                                             position=0 if media["isLive"] else media["startPositionMs"] / 1000)
        except asyncio.CancelledError:
            raise
        except Exception as error:
            self.loaded = False
            emit({"event": "error", "message": safe_error(error)})

    async def command(self, action, value=None):
        if self.cast:
            controller = self.cast.media_controller
            if action == "play":
                await asyncio.to_thread(controller.play)
            elif action == "pause":
                await asyncio.to_thread(controller.pause)
            elif action == "stop":
                await asyncio.to_thread(controller.stop)
                self.loaded = False
            elif action == "seek":
                await asyncio.to_thread(controller.seek, validate_position(value))
            elif action == "volume":
                await asyncio.to_thread(self.cast.set_volume, validate_volume(value))
            else:
                raise RequestError("Unsupported remote command.")
        elif self.air:
            remote = self.air.remote_control
            if action == "play":
                await remote.play()
            elif action == "pause":
                await remote.pause()
            elif action == "stop":
                await remote.stop()
                if self.stream_task:
                    self.stream_task.cancel()
                self.loaded = False
            elif action == "seek":
                await remote.set_position(int(validate_position(value)))
            elif action == "volume":
                await self.air.audio.set_volume(validate_volume(value) * 100)
            else:
                raise RequestError("Unsupported remote command.")
        else:
            raise RequestError("Connect to a receiver first.")
        return {}

    async def status(self):
        if self.cast:
            if not self.cast.socket_client.is_connected:
                return {"connected": False, "name": self.device_name, "state": "disconnected", "playingOurMedia": False}
            status = self.cast.media_controller.status
            # Never confirm our media from an unrelated pre-existing session.
            confirmed = self.loaded and status.content_id == self.expected_url
            return {"connected": True, "name": self.device_name, "state": status.player_state.lower(),
                    "position": status.adjusted_current_time, "duration": status.duration,
                    "playingOurMedia": confirmed and status.player_state == "PLAYING"}
        if self.air:
            playing = await self.air.metadata.playing()
            from pyatv.const import DeviceState
            # A title is not an identity: unrelated items can share one, especially
            # the fallback "Rooster TV" title. Missing identifiers fail closed.
            confirmed = self.loaded and self.expected_url is not None and playing.content_identifier == self.expected_url
            return {"connected": True, "name": self.device_name, "state": playing.device_state.name.lower(),
                    "position": playing.position, "duration": playing.total_time,
                    "playingOurMedia": confirmed and playing.device_state == DeviceState.Playing}
        return {"connected": False, "state": "disconnected"}

    async def disconnect(self):
        if self.pairing:
            with contextlib.suppress(Exception):
                await self.pairing.close()
        self.pairing = self.pair_device = None
        if self.stream_task:
            self.stream_task.cancel()
            with contextlib.suppress(asyncio.CancelledError, Exception):
                await self.stream_task
            self.stream_task = None
        if self.air:
            tasks = self.air.close()
            if tasks:
                await asyncio.gather(*tasks, return_exceptions=True)
        if self.cast:
            with contextlib.suppress(Exception):
                await asyncio.to_thread(self.cast.disconnect)
        self.cast = self.air = None
        self.protocol = self.device_name = self.expected_url = None
        self.loaded = False
        return {"connected": False}

    async def close(self):
        await self.disconnect()
        if self.browser:
            await asyncio.to_thread(self.browser.stop_discovery)
        for cast in self.cast_devices.values():
            with contextlib.suppress(Exception):
                await asyncio.to_thread(cast.disconnect)

    async def dispatch(self, request):
        action = request.get("action")
        if action == "hello":
            import pychromecast  # noqa: F401 - validate frozen runtime imports
            import pyatv  # noqa: F401
            return {"protocolVersion": PROTOCOL_VERSION, "protocols": ["cast", "airplay"]}
        if action == "discover":
            return await self.discover(request.get("protocol"), request.get("hosts"))
        if action == "connect":
            return await self.connect(request.get("protocol"), request.get("deviceId"))
        if action == "pair":
            return await self.finish_pairing(request.get("pin"))
        if action == "load":
            return await self.load(request.get("media", {}))
        if action == "status":
            return await self.status()
        if action == "disconnect":
            return await self.disconnect()
        if action in ("play", "pause", "stop", "seek", "volume"):
            return await self.command(action, request.get("value"))
        raise RequestError("Unknown operation.")


def validate_position(value):
    if isinstance(value, bool) or not isinstance(value, (int, float)) or not math.isfinite(value) or value < 0:
        raise RequestError("Invalid playback position.")
    return value


def validate_volume(value):
    value = validate_position(value)
    if value > 1:
        raise RequestError("Volume must be between zero and one.")
    return value


async def main():
    logging.disable(logging.CRITICAL)
    sender = Sender()
    try:
        while True:
            line = await asyncio.to_thread(sys.stdin.readline, MAX_LINE + 1)
            if not line:
                break
            request_id = None
            try:
                if len(line) > MAX_LINE or not line.endswith("\n"):
                    raise RequestError("Request is too large.")
                request = json.loads(line)
                if not isinstance(request, dict):
                    raise RequestError("Expected a request object.")
                request_id = request.get("id")
                if request.get("action") == "shutdown":
                    break
                result = await asyncio.wait_for(sender.dispatch(request), timeout=25)
                emit({"id": request_id, "ok": True, **result})
            except Exception as error:
                emit({"id": request_id, "ok": False, "message": safe_error(error)})
    finally:
        await sender.close()


if __name__ == "__main__":
    asyncio.run(main())
