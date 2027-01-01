#!/usr/bin/env python3
"""A truck on a desk: an ELM327 over TCP that drives a short scripted trip.

For CVDrive on the Android emulator, which has no OBD dongle. The app's debug
build connects to it as a Wi-Fi dongle (Test bench → Use test dongle, 10.0.2.2:35000).

What it answers comes from a real 2018 Nissan Frontier (app/src/test/resources/
truck_2018.json, the VIN's serial masked); speed, rpm, throttle, load, air flow,
temperatures, fuel and voltage are computed from the script below, so the trip moves.
While it runs it also sets the emulator's GPS once a second (adb emu geo fix) along
a made-up road in empty Nevada, so the route matches the speed.

    python3 tools/fake_truck.py             # one trip from the app's first connection, then the key stays off
    python3 tools/fake_truck.py --loop      # trips forever
    python3 tools/fake_truck.py --no-gps    # leave the emulator's location alone
    python3 tools/fake_truck.py --hot       # the engine overheats (coolant to 245 °F): the warning
    python3 tools/fake_truck.py --fuel 13 --volts 12.2   # low fuel, not charging

Read-only, like the app: it answers only what it is asked.
"""
import argparse
import asyncio
import json
import math
import subprocess
import time
from pathlib import Path

FIXTURE = Path(__file__).resolve().parent.parent / "app/src/test/resources/truck_2018.json"
SNAPSHOT = json.loads(FIXTURE.read_text())
START = (39.50, -116.50)  # empty Nevada: never a real place of ours
EARTH_M = 6_371_000.0

# (phase, seconds). The drive's speed follows DRIVE below.
SCRIPT = [("key off", 12), ("ignition", 6), ("idle", 15), ("drive", 170), ("idle", 12), ("key off", 30)]
# (seconds into the drive, mph): accelerate, cruise, slow for a bend, again, stop.
DRIVE = [(0, 0), (14, 40), (45, 45), (60, 62), (95, 62), (105, 28), (118, 28), (130, 55), (155, 50), (170, 0)]


def interpolate(points, t):
    for (t0, v0), (t1, v1) in zip(points, points[1:]):
        if t0 <= t <= t1:
            return v0 + (v1 - v0) * (t - t0) / (t1 - t0)
    return points[-1][1]


class Truck:
    """The truck's state at any moment of the script."""

    def __init__(self, loop_forever, hot=False, fuel=62.0, volts=14.12):
        self.loop_forever = loop_forever
        self.started = None  # the script starts when the app first connects
        self.lat, self.lon = START
        self.heading = 62.0
        self.fuel = fuel
        self.hot = hot
        self.running_volts = volts
        self.coolant_f = 205.0 if hot else 68.0
        self.speed = 0.0
        self.last = time.monotonic()
        self.total = sum(seconds for _, seconds in SCRIPT)

    def phase(self, now=None):
        if self.started is None:
            return "waiting", 0.0
        t = (now or time.monotonic()) - self.started
        if self.loop_forever:
            t %= self.total
        for name, seconds in SCRIPT:
            if t < seconds:
                return name, t
            t -= seconds
        return "key off", t

    def step(self):
        """Advance a second's worth of physics: speed, heading, position, warm-up, fuel."""
        now = time.monotonic()
        dt = now - self.last
        self.last = now
        name, t = self.phase(now)
        self.speed = interpolate(DRIVE, t) if name == "drive" else 0.0
        running = name in ("idle", "drive")
        if running:
            self.coolant_f = min(245.0, self.coolant_f + dt * 0.5) if self.hot else min(195.0, self.coolant_f + dt * 0.9)
            self.fuel = max(5.0, self.fuel - dt * (0.004 + self.speed * 0.0002))
        if self.speed > 0:
            # A gently winding road: the heading drifts and swings at the slow bend.
            self.heading += dt * (6 * math.sin(t / 23) + (25 if 100 < t < 118 else 0) / 18)
            metres = self.speed * 0.44704 * dt
            self.lat += math.degrees(metres * math.cos(math.radians(self.heading)) / EARTH_M)
            self.lon += math.degrees(metres * math.sin(math.radians(self.heading)) / EARTH_M /
                                     math.cos(math.radians(self.lat)))
        return name

    def values(self):
        name, t = self.phase()
        running = name in ("idle", "drive")
        accelerating = name == "drive" and interpolate(DRIVE, t + 1) > self.speed + 0.3
        throttle = 0.0 if not running else (34.0 if accelerating else (16.0 if self.speed > 1 else 0.0))
        rpm = 0.0 if not running else 690 + self.speed * 27 + throttle * 9
        return {
            "alive": name not in ("key off", "waiting"),
            "running": running,
            "rpm": rpm,
            "speed": self.speed,
            "throttle": 14.5 + throttle * 0.6 if running else 14.1,
            "pedal": 15.3 + throttle if running else 15.3,
            "load": 22 + throttle * 1.3 if running else 0,
            "maf": rpm / 260 * (1 + throttle / 40) if running else 0,
            "coolant": self.coolant_f,
            "intake": 64.0 + (8 if running else 0),
            "fuel": self.fuel,
            "volts": self.running_volts if running else 12.1,
        }


def byte(v):
    return f"{max(0, min(255, round(v))):02X}"


def word(v):
    return f"{max(0, min(65535, round(v))):04X}"


def c_byte(fahrenheit):
    return byte((fahrenheit - 32) * 5 / 9 + 40)


def computed(code, v):
    """The PIDs this script moves, as the ECU would encode them; None for the rest."""
    return {
        "0C": lambda: word(v["rpm"] * 4),
        "0D": lambda: byte(v["speed"] / 0.621371),
        "11": lambda: byte(v["throttle"] * 255 / 100),
        "45": lambda: byte(max(0, v["throttle"] - 14) * 255 / 100),
        "49": lambda: byte(v["pedal"] * 255 / 100),
        "4A": lambda: byte(v["pedal"] / 2 * 255 / 100),
        "04": lambda: byte(v["load"] * 255 / 100),
        "10": lambda: word(v["maf"] * 100),
        "05": lambda: c_byte(v["coolant"]),
        "0F": lambda: c_byte(v["intake"]),
        "2F": lambda: byte(v["fuel"] * 255 / 100),
        "42": lambda: word(v["volts"] * 1000),
    }.get(code, lambda: None)()


class Elm:
    """One client's ELM327: echo, protocol, the answers."""

    def __init__(self, truck):
        self.truck = truck
        self.echo = True
        self.forced = False
        self.asked = 0

    def answer(self, cmd, v):
        if cmd == "012F" and self.truck.old_bus:
            return ["NO DATA"]
        if cmd.startswith("01") and len(cmd) == 4:
            data = computed(cmd[2:], v)
            if data is not None:
                return [f"41{cmd[2:]}{data}"]
        if cmd == "0902" and self.truck.vin:
            return vin_lines(self.truck.vin) if self.truck.old_bus else vin_frames(self.truck.vin)
        scene = "idle" if v["running"] else "engine_stopped"
        for s in (scene, "first_seconds"):
            if cmd in SNAPSHOT[s]:
                return SNAPSHOT[s][cmd]
        return ["NO DATA"]

    def many(self, cmd, v):
        body = "41"
        for i in range(2, len(cmd), 2):
            code = cmd[i:i + 2]
            for line in self.answer("01" + code, v):
                compact = line.replace(" ", "")
                if compact.startswith("41" + code):
                    body += compact[2:]
                    break
        if body == "41":
            return ["NO DATA"]
        size = len(body) // 2
        if size <= 7:
            return [body]
        lines = [f"{size:03X}", "0:" + body[:12]]
        rest, n = body[12:], 1
        while rest:
            lines.append(f"{n % 16:X}:" + rest[:14].ljust(14, "0"))
            rest, n = rest[14:], n + 1
        return lines

    def reply(self, command):
        cmd = command.upper().replace(" ", "")
        self.asked += 1
        v = self.truck.values()
        if cmd == "ATZ":
            self.echo, self.forced = True, False
            return ["ELM327 v1.5"]
        if cmd == "ATE0":
            self.echo = False
            return ["OK"]
        if cmd.startswith("ATSP"):
            self.forced = cmd != "ATSP0"
            return ["OK"]
        if cmd in ("ATL0", "ATS0", "ATH0", "ATH1", "ATAT1"):
            return ["OK"]
        if cmd == "ATI":
            return ["ELM327 v1.5"]
        if cmd == "AT@1":
            return ["OBDII to RS232 Interpreter"]
        if cmd == "ATDP":
            return ["AUTO, SAE J1850 PWM" if self.truck.old_bus else "AUTO, ISO 15765-4 (CAN 11/500)"]
        if cmd == "ATDPN":
            return ["A1" if self.truck.old_bus else "A6"]
        if cmd == "ATRV":
            # The Veepeak reads about 0.76 V under the ECU.
            return [f"{(v['volts'] if v['alive'] else 12.3) - 0.76:.1f}V"]
        if cmd.startswith(("AT", "ST")):
            return ["?"]
        if not v["alive"]:
            return ["NO DATA" if self.forced else "UNABLE TO CONNECT"]
        if cmd.startswith("01") and len(cmd) % 2:
            cmd = cmd[:-1]  # the answer count
        if cmd.startswith("01") and len(cmd) > 4:
            return ["NO DATA"] if self.truck.old_bus else self.many(cmd, v)
        return self.answer(cmd, v)


async def serve_client(truck, clients, reader, writer):
    elm = Elm(truck)
    clients.add(elm)
    if truck.started is None:
        truck.started = time.monotonic()
        truck.last = truck.started
    peer = writer.get_extra_info("peername")
    print(f"\n[dongle] connected: {peer}")
    buffer = b""
    try:
        while True:
            data = await reader.read(256)
            if not data:
                break
            buffer += data
            while b"\r" in buffer:
                raw, _, buffer = buffer.partition(b"\r")
                command = raw.decode("ascii", "ignore").strip()
                if not command:
                    continue
                lines = ([command] if elm.echo else []) + elm.reply(command)
                await asyncio.sleep(0.04)  # a BLE dongle's pace, about 16 answers a second
                writer.write(("\r".join(lines) + "\r\r>").encode())
                await writer.drain()
    except ConnectionError:
        pass
    finally:
        clients.discard(elm)
        writer.close()
        print(f"\n[dongle] disconnected: {peer}")


def geo_fix(truck, serial):
    knots = truck.speed * 0.868976
    subprocess.run(
        ["adb", "-s", serial, "emu", "geo", "fix", f"{truck.lon:.6f}", f"{truck.lat:.6f}", "1650", "11", f"{knots:.1f}"],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5, check=False,
    )


async def tick(truck, clients, args):
    last_asked = 0
    while True:
        name = truck.step()
        if not args.no_gps:
            await asyncio.to_thread(geo_fix, truck, args.serial)
        v = truck.values()
        asked = sum(c.asked for c in clients)
        _, t = truck.phase()
        print(f"\r{name:>8} {t:5.0f}s  {v['speed']:4.0f} mph  {v['rpm']:5.0f} rpm  coolant {v['coolant']:4.0f}°F  "
              f"fuel {v['fuel']:4.1f}%  dongle {'on' if clients else '--'} {asked - last_asked:3d}/s   ", end="", flush=True)
        last_asked = asked
        await asyncio.sleep(1)


def vin_frames(vin):
    """Mode 09 PID 02 as a CAN ECU sends it: 20 bytes in three ISO-TP frames."""
    h = vin.encode("ascii").hex().upper()
    return ["014", "0:490201" + h[:6], "1:" + h[6:20], "2:" + h[20:34]]


def vin_lines(vin):
    """The same on a bus before CAN: five numbered lines of four characters."""
    h = vin.encode("ascii").ljust(20, b"\0").hex().upper()
    return [f"4902{i + 1:02X}" + h[i * 8:i * 8 + 8] for i in range(5)]


async def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--port", type=int, default=35000)
    parser.add_argument("--loop", action="store_true", help="drive again and again")
    parser.add_argument("--no-gps", action="store_true", help="do not set the emulator's location")
    parser.add_argument("--serial", default="emulator-5554", help="the emulator adb talks to")
    parser.add_argument("--hot", action="store_true", help="the engine overheats: coolant from 205 to 245 °F")
    parser.add_argument("--fuel", type=float, default=62.0, help="the fuel level at the start, %%")
    parser.add_argument("--volts", type=float, default=14.12, help="the voltage with the engine running")
    parser.add_argument("--vin", default="", help="another VIN to report (17 characters), to play a second vehicle")
    parser.add_argument("--old-bus", action="store_true", help="a car before CAN: SAE J1850 PWM, no fuel level")
    args = parser.parse_args()
    if args.vin and len(args.vin) != 17:
        parser.error("a VIN has 17 characters")
    truck = Truck(args.loop, hot=args.hot, fuel=args.fuel, volts=args.volts)
    truck.vin, truck.old_bus = args.vin.upper(), args.old_bus
    if args.old_bus and not args.vin:
        truck.vin = "2MEFM75W04X000000"  # made up
    clients = set()
    server = await asyncio.start_server(lambda r, w: serve_client(truck, clients, r, w), "127.0.0.1", args.port)
    print(f"Fake truck on 127.0.0.1:{args.port} (the emulator's 10.0.2.2:{args.port}). "
          f"Script: {', '.join(f'{n} {s}s' for n, s in SCRIPT)}.")
    async with server:
        await asyncio.gather(server.serve_forever(), tick(truck, clients, args))


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        print()
