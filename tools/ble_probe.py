"""
BLE probe for OBD adapters (built for the Hyper Tough HT500 "OBDII").

  py -3.12 ble_probe.py                 # scan, connect to "OBDII", dump + probe
  py -3.12 ble_probe.py --scan          # just list nearby BLE devices
  py -3.12 ble_probe.py --address AA:BB:CC:DD:EE:FF
  py -3.12 ble_probe.py --no-probe      # dump services only, write nothing

Everything printed is also saved to ble_probe_<time>.txt next to this script.

Probing only writes ELM327 text commands (ATZ, ATI, ...) and skips firmware-update
services, so it can't change the adapter.
"""
import argparse
import asyncio
import datetime
import os
import sys

from bleak import BleakClient, BleakScanner

LOG_PATH = os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    f"ble_probe_{datetime.datetime.now():%Y%m%d_%H%M%S}.txt",
)
_log = open(LOG_PATH, "w", encoding="utf-8")


def out(msg=""):
    print(msg)
    _log.write(msg + "\n")
    _log.flush()


def hexs(b: bytes) -> str:
    return " ".join(f"{x:02X}" for x in b)


def ascii_(b: bytes) -> str:
    return "".join(chr(x) if 32 <= x < 127 else "." for x in b)


def short(uuid: str) -> str:
    u = uuid.upper()
    if u.startswith("0000") and u.endswith("-0000-1000-8000-00805F9B34FB"):
        return u[4:8]
    return u


# Never write to these: GAP/GATT/device info/battery, plus firmware-update (OTA/DFU) services.
SKIP_WRITE_SERVICES = {
    "1800", "1801", "180A", "180F",
    "F000FFC0-0451-4000-B000-000000000000",   # TI OAD (CC254x firmware update)
    "FE59",                                    # Nordic secure DFU
    "00001530-1212-EFDE-1523-785FEABCD123",   # Nordic legacy DFU
}

ELM_COMMANDS = ["ATZ", "ATI", "AT@1", "ATE0", "ATRV", "ATDP", "0100", "010C"]


async def scan(seconds: float, show_all: bool = False):
    out(f"Scanning {seconds:.0f}s...")
    found = await BleakScanner.discover(timeout=seconds, return_adv=True)
    rows = sorted(found.values(), key=lambda da: -(da[1].rssi or -999))
    hidden = 0
    for dev, adv in rows:
        name = adv.local_name or dev.name
        if not name and not show_all:
            hidden += 1
            continue
        name = name or "(no name)"
        out(f"  {dev.address}  {adv.rssi:>4} dBm  {name}")
        if adv.service_uuids:
            out(f"      adv services: {', '.join(short(u) for u in adv.service_uuids)}")
        for cid, data in adv.manufacturer_data.items():
            out(f"      manufacturer 0x{cid:04X}: {hexs(data)}  '{ascii_(data)}'")
        for u, data in adv.service_data.items():
            out(f"      service data {short(u)}: {hexs(data)}")
    if hidden:
        out(f"  (+{hidden} devices with no name; use --all to show them)")
    return rows


async def dump_and_probe(address: str, probe: bool):
    out(f"\nConnecting to {address}...")
    async with BleakClient(address, timeout=20.0) as client:
        out(f"Connected. MTU={client.mtu_size}")
        out("\n=== GATT table ===")
        notify_chars, write_chars = [], []
        for svc in client.services:
            s = short(svc.uuid)
            out(f"\nService {s}  ({svc.description})")
            for ch in svc.characteristics:
                props = ",".join(ch.properties)
                out(f"  Char {short(ch.uuid)}  handle=0x{ch.handle:04X}  [{props}]  ({ch.description})")
                if "read" in ch.properties:
                    try:
                        v = await client.read_gatt_char(ch)
                        out(f"      value: {hexs(v)}   '{ascii_(v)}'")
                    except Exception as e:
                        out(f"      read failed: {e}")
                for d in ch.descriptors:
                    try:
                        dv = await client.read_gatt_descriptor(d.handle)
                        out(f"      desc {short(d.uuid)} ({d.description}): {hexs(dv)}  '{ascii_(dv)}'")
                    except Exception as e:
                        out(f"      desc {short(d.uuid)} ({d.description}): read failed: {e}")
                if s in SKIP_WRITE_SERVICES:
                    continue
                if {"notify", "indicate"} & set(ch.properties):
                    notify_chars.append(ch)
                if {"write", "write-without-response"} & set(ch.properties):
                    write_chars.append(ch)

        if not probe:
            return
        out("\n=== Probe ===")
        if not notify_chars or not write_chars:
            out("No notify+write characteristic pair outside standard services; nothing to probe.")
            return

        rx = []

        def make_handler(uuid):
            def handler(_, data: bytearray):
                rx.append((uuid, bytes(data)))
                out(f"    <- {short(uuid)}: {hexs(data)}   '{ascii_(data)}'")
            return handler

        for ch in notify_chars:
            try:
                await client.start_notify(ch, make_handler(ch.uuid))
                out(f"Subscribed to {short(ch.uuid)}")
            except Exception as e:
                out(f"Subscribe to {short(ch.uuid)} failed: {e}")

        out("Listening 3s for anything the adapter sends on its own...")
        await asyncio.sleep(3)

        for wc in write_chars:
            out(f"\n-- Writing ELM327 commands to {short(wc.uuid)} --")
            with_response = "write" in wc.properties
            for cmd in ELM_COMMANDS:
                payload = (cmd + "\r").encode()
                before = len(rx)
                out(f"  -> {cmd}")
                try:
                    for i in range(0, len(payload), 20):
                        await client.write_gatt_char(wc, payload[i:i + 20], response=with_response)
                except Exception as e:
                    out(f"     write failed: {e}")
                    break
                await asyncio.sleep(3.0 if cmd in ("ATZ", "0100") else 1.5)
                if len(rx) == before:
                    out("     (no reply)")

        out("\n=== Summary ===")
        if not rx:
            out("The adapter never sent any data. It most likely doesn't use ELM327 text commands.")
        else:
            text = "".join(ascii_(d) for _, d in rx)
            elm = ">" in text or "ELM" in text.upper()
            out(f"Received {len(rx)} notifications. ELM327 prompt/ID seen: {'YES' if elm else 'no'}")


async def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--name", default="OBDII", help="device name to look for (default OBDII)")
    ap.add_argument("--address", help="connect to this address directly")
    ap.add_argument("--scan", action="store_true", help="only list devices")
    ap.add_argument("--seconds", type=float, default=10)
    ap.add_argument("--all", action="store_true", help="also list devices with no name")
    ap.add_argument("--no-probe", action="store_true", help="dump services only, don't write anything")
    a = ap.parse_args()

    out(f"BLE probe {datetime.datetime.now():%Y-%m-%d %H:%M:%S}  (log: {LOG_PATH})")
    address = a.address
    if not address:
        rows = await scan(a.seconds, a.all)
        if a.scan:
            return
        match = [d for d, adv in rows if (adv.local_name or d.name or "").lower() == a.name.lower()]
        if not match:
            match = [d for d, adv in rows if a.name.lower() in (adv.local_name or d.name or "").lower()]
        if not match:
            out(f"\nNo device named '{a.name}' found. Is the adapter plugged in (ignition on) and your "
                f"phone's Bluetooth off? Try --address with the address from nRF Connect.")
            return
        address = match[0].address
    await dump_and_probe(address, probe=not a.no_probe)
    out(f"\nSaved to {LOG_PATH}")


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        pass
    except Exception as e:
        out(f"\nERROR: {type(e).__name__}: {e}")
        sys.exit(1)
