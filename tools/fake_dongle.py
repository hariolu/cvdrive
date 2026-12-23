#!/usr/bin/env python3
"""The desk truck's dongle over Bluetooth LE, for CVDrive on the Android emulator.

tools/fake_truck.py is a Wi-Fi dongle, which skips everything Android does about a
Bluetooth one: seeing it come into reach, waking the app, losing the link. This is
that part, a peripheral shaped like the Veepeak OBDCheck BLE (service FFF0, write
FFF2, answers on FFF1, no advertising while connected) on the emulator's virtual
radio, with the truck's bytes from fake_truck.py.

    ~/Android/Sdk/emulator/emulator -avd <name> -packet-streamer-endpoint default
    pip install bumble
    python3 tools/fake_dongle.py            # then one command a line on port 35010:

    echo "drop"    | nc -q0 127.0.0.1 35010   the link breaks, the dongle advertises on at once
    echo "away"    | nc -q0 127.0.0.1 35010   the phone walked off: no link, nothing heard
    echo "near"    | nc -q0 127.0.0.1 35010   back in reach
    echo "engine"  | nc -q0 127.0.0.1 35010   the engine runs
    echo "off"     | nc -q0 127.0.0.1 35010   the key is off
    echo "mute"    | nc -q0 127.0.0.1 35010   connected, and answers nothing
"""
import argparse
import asyncio
import time

from bumble.core import UUID, AdvertisingData
from bumble.device import Device, DeviceConfiguration
from bumble.gatt import Characteristic, CharacteristicValue, Service
from bumble.hci import Address, HCI_Error, OwnAddressType
from bumble.transport import open_transport

from fake_truck import Elm

NAME = "VEEPEAK"


class Truck:
    """A truck whose key is in the hand of whoever types the commands."""

    def __init__(self):
        self.running = False

    def values(self):
        on = self.running
        return {
            "alive": on, "running": on, "rpm": 700.0 if on else 0.0, "speed": 25.0 if on else 0.0,
            "throttle": 16.0, "pedal": 15.3, "load": 22 if on else 0, "maf": 3.0 if on else 0,
            "coolant": 150.0, "intake": 64.0, "fuel": 62.0, "volts": 14.1 if on else 12.1,
        }


class Dongle:
    def __init__(self, truck):
        self.truck = truck
        self.elm = Elm(truck)
        self.device = None
        self.notify = None
        self.connection = None
        self.near = True
        self.mute = False
        self.buffer = b""

    def log(self, text):
        print(time.strftime("%H:%M:%S"), text, flush=True)

    async def start(self, transport):
        config = DeviceConfiguration(name=NAME, address=Address("C0:DE:00:0B:D0:01"), advertising_interval_min=100,
                                     advertising_interval_max=100)
        self.device = Device.from_config_with_hci(config, transport.source, transport.sink)
        self.notify = Characteristic(UUID("FFF1"), Characteristic.Properties.NOTIFY, Characteristic.READABLE, b"")
        write = Characteristic(
            UUID("FFF2"),
            Characteristic.Properties.WRITE | Characteristic.Properties.WRITE_WITHOUT_RESPONSE,
            Characteristic.WRITEABLE, CharacteristicValue(write=self.written))
        self.device.add_service(Service(UUID("FFF0"), [self.notify, write]))
        self.device.on("connection", self.connected)
        await self.device.power_on()
        # A public address, as the Veepeak's: Android's own watch for a companion looks for no other kind.
        self.log(f"address {self.device.public_address.to_string(False)}")
        await self.advertise()

    async def advertise(self):
        if not self.near or self.connection or self.device.is_advertising:
            return
        data = bytes(AdvertisingData([(AdvertisingData.COMPLETE_LOCAL_NAME, NAME.encode()),
                                      (AdvertisingData.FLAGS, bytes([6]))]))
        try:
            await self.device.start_advertising(advertising_data=data, scan_response_data=data, auto_restart=False,
                                                own_address_type=OwnAddressType.PUBLIC)
        except HCI_Error as e:
            # The virtual radio forgets the advertisement a connection used up a moment later than we do.
            self.log(f"advertising again in a second ({e})")
            await asyncio.sleep(1)
            return await self.advertise()
        self.log("advertising")

    def connected(self, connection):
        self.connection = connection
        self.buffer = b""
        self.log("connected")

        def gone(reason):
            self.connection = None
            self.log(f"disconnected ({reason})")
            asyncio.ensure_future(self.advertise())

        connection.on("disconnection", gone)

    async def written(self, connection, value):
        self.buffer += bytes(value)
        while b"\r" in self.buffer:
            raw, _, self.buffer = self.buffer.partition(b"\r")
            command = raw.decode("ascii", "ignore").strip()
            if self.mute or not command:
                continue
            echo = [command] if self.elm.echo else []
            text = "\r".join(echo + self.elm.reply(command)) + "\r\r>"
            data = text.encode()
            for i in range(0, len(data), 20):
                await self.device.notify_subscriber(connection, self.notify, data[i:i + 20])

    async def command(self, word):
        self.log(f"> {word}")
        if word == "engine":
            self.truck.running = True
        elif word == "off":
            self.truck.running = False
        elif word == "mute":
            self.mute = True
        elif word in ("near", "drop", "away"):
            self.mute = False
            self.near = word != "away"
            if word != "near" and self.connection:
                await self.connection.disconnect()
            if not self.near and self.device.is_advertising:
                try:
                    await self.device.stop_advertising()
                except HCI_Error:
                    pass  # it had just stopped by itself, for a connection
            await self.advertise()
        else:
            self.log("no such command")


async def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--transport", default="android-netsim")
    parser.add_argument("--port", type=int, default=35010)
    args = parser.parse_args()
    dongle = Dongle(Truck())

    async def client(reader, writer):
        async for line in reader:
            await dongle.command(line.decode().strip())
        writer.close()

    async with await open_transport(args.transport) as transport:
        await dongle.start(transport)
        server = await asyncio.start_server(client, "127.0.0.1", args.port)
        async with server:
            await server.serve_forever()


if __name__ == "__main__":
    asyncio.run(main())
