"""
Pull the OBD adapter conversation out of an Android Bluetooth HCI snoop log (btsnoop_hci.log)
or an iPhone PacketLogger capture (sysdiagnose logs/Bluetooth/bluetoothd-hci-latest.pklg).

Use it to learn the private protocol the Innova/Hyper Tough HT500 speaks with the RepairSolutions2
app: capture on an Android phone while RepairSolutions2 shows live data, then run

    py -3.12 tools/btsnoop_extract.py btsnoop_hci.log [--addr DC:0D:30:62:03:54] [--out conv.txt]

Prints a timeline of app->adapter (TX) and adapter->app (RX) payloads for both transports:
  * BLE: ATT writes / notifications / indications (with the handle -> UUID map when the capture
    includes service discovery)
  * Classic: RFCOMM (SPP) data frames

Read-only: this only parses a file.
"""
import argparse
import struct
import sys
from collections import defaultdict
from datetime import datetime, timedelta, timezone

Y2000 = datetime(2000, 1, 1, tzinfo=timezone.utc)
BTSNOOP_Y2000_US = 0x00E03AB44A676000   # btsnoop timestamps count microseconds from year 0


def hexs(b):
    return " ".join(f"{x:02X}" for x in b)


def asc(b):
    return "".join(chr(x) if 32 <= x < 127 else "." for x in b)


PKLG_TYPES = {0x00: (0x01, False), 0x01: (0x04, True), 0x02: (0x02, False), 0x03: (0x02, True)}


def pklg_records(f):
    """Apple PacketLogger (.pklg, from an iPhone sysdiagnose: logs/Bluetooth/bluetoothd-hci-latest.pklg).
    Record: u32 length, u32 secs, u32 usecs, u8 type, data (no H4 byte). Big-endian; some files are
    little-endian, detected by which length reading is plausible."""
    first = f.read(4)
    f.seek(0)
    endian = ">" if struct.unpack(">I", first)[0] < 0x10000 else "<"
    while True:
        rh = f.read(4)
        if len(rh) < 4:
            return
        ln = struct.unpack(endian + "I", rh)[0]
        if ln < 9 or ln > 0x100000:
            print(f"warning: bad record length {ln}; stopping", file=sys.stderr)
            return
        body = f.read(ln)
        if len(body) < ln:
            return  # truncated capture
        secs, usecs = struct.unpack(endian + "II", body[:8])
        kind = PKLG_TYPES.get(body[8])
        if kind is None:  # notes, SCO, power events, vendor logs
            continue
        # PacketLogger stores local wall-clock time as if it were UTC, so do not shift it again.
        when = datetime.fromtimestamp(secs + usecs / 1e6, tz=timezone.utc).replace(tzinfo=None)
        yield when, kind[1], kind[0], body[9:]


def records(path):
    with open(path, "rb") as f:
        hdr = f.read(16)
        if hdr[:8] != b"btsnoop\0":
            f.seek(0)
            yield from pklg_records(f)
            return
        _ver, link = struct.unpack(">II", hdr[8:16])
        if link not in (1001, 1002):
            print(f"warning: datalink {link}; expected 1002 (H4)", file=sys.stderr)
        while True:
            rh = f.read(24)
            if len(rh) < 24:
                return
            _orig, incl, flags, _drops, ts = struct.unpack(">IIIIq", rh)
            data = f.read(incl)
            when = (Y2000 + timedelta(microseconds=ts - BTSNOOP_Y2000_US)).astimezone()
            received = bool(flags & 1)
            if link == 1002:
                ptype, data = data[0], data[1:]
            else:  # 1001 = unencapsulated HCI; flags bit1 says command/event
                ptype = 0x04 if flags & 2 else 0x02
            yield when, received, ptype, data


def uuid_str(b):
    if len(b) == 2:
        return f"{struct.unpack('<H', b)[0]:04X}"
    if len(b) == 16:
        h = b[::-1].hex()
        return f"{h[:8]}-{h[8:12]}-{h[12:16]}-{h[16:20]}-{h[20:]}"
    return b.hex()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("log")
    ap.add_argument("--addr", help="only this remote address (connection is matched via HCI connect events)")
    ap.add_argument("--out", help="also write the timeline here")
    args = ap.parse_args()
    want = args.addr.upper() if args.addr else None

    handle_addr = {}                    # ACL handle -> remote address
    frag = {}                           # (handle, dir) -> [expected_len, bytes]
    rfcomm_cids = set()                 # (handle, cid) pairs carrying RFCOMM
    pending_l2cap = {}                  # (handle, ident) -> our source cid for a PSM 3 request
    att_handles = {}                    # (handle, att_handle) -> uuid
    last_read = {}                      # ACL handle -> ATT handle of the outstanding Read Request
    out_lines = []
    counts = defaultdict(int)

    def emit(when, direction, kind, payload):
        line = f"{when.strftime('%H:%M:%S.%f')[:-3]}  {direction}  {kind:<18} {hexs(payload)}   |{asc(payload)}|"
        out_lines.append(line)
        counts[(direction, kind.split()[0])] += 1

    for when, rx, ptype, data in records(args.log):
        if ptype == 0x04 and len(data) >= 2:   # HCI event: learn handle -> address
            evt = data[0]
            p = data[2:]
            if evt == 0x03 and len(p) >= 9 and p[0] == 0:             # Connection Complete (classic)
                h = struct.unpack("<H", p[1:3])[0]
                handle_addr[h] = ":".join(f"{x:02X}" for x in p[3:9][::-1])
            elif evt == 0x3E and len(p) >= 12 and p[0] in (0x01, 0x0A, 0x29) and p[1] == 0:  # LE (Enhanced) Conn Complete (v1/v2)
                h = struct.unpack("<H", p[2:4])[0]
                handle_addr[h] = ":".join(f"{x:02X}" for x in p[6:12][::-1])
            continue
        if ptype != 0x02 or len(data) < 4:
            continue
        hf, ln = struct.unpack("<HH", data[:4])
        h, pb = hf & 0x0FFF, (hf >> 12) & 0x3
        body = data[4:4 + ln]
        key = (h, rx)
        if pb in (0x0, 0x2):        # start of L2CAP PDU
            if len(body) < 4:
                continue
            l2len = struct.unpack("<H", body[:2])[0]
            frag[key] = [l2len + 4, bytearray(body)]
        elif pb == 0x1 and key in frag:
            frag[key][1] += body
        else:
            continue
        need, buf = frag[key]
        if len(buf) < need:
            continue
        del frag[key]
        pdu = bytes(buf[:need])
        cid = struct.unpack("<H", pdu[2:4])[0]
        pl = pdu[4:]
        addr = handle_addr.get(h, f"handle{h:#x}")
        if want and addr != want:
            continue
        direction = "RX" if rx else "TX"

        if cid == 0x0001 and len(pl) >= 4:   # L2CAP signalling: find RFCOMM (PSM 3) channels
            code, ident = pl[0], pl[1]
            if code == 0x02 and len(pl) >= 8 and struct.unpack("<H", pl[4:6])[0] == 0x0003:
                pending_l2cap[(h, ident)] = struct.unpack("<H", pl[6:8])[0]
            elif code == 0x03 and len(pl) >= 12 and (h, ident) in pending_l2cap:
                dcid, scid, result = struct.unpack("<HHH", pl[4:10])
                if result == 0:
                    rfcomm_cids.add((h, dcid))
                    rfcomm_cids.add((h, scid))
            continue

        if cid == 0x0004 and pl:              # ATT
            op = pl[0]
            if op == 0x09 and len(pl) >= 2:   # Read By Type Response: characteristic declarations
                n = pl[1]
                for i in range(2, len(pl) - n + 1, n):
                    item = pl[i:i + n]
                    if n in (7, 21):
                        vh = struct.unpack("<H", item[3:5])[0]
                        att_handles[(h, vh)] = uuid_str(item[5:])
            elif op == 0x0A and len(pl) >= 3:   # Read Request: remember the handle for the response
                last_read[h] = struct.unpack("<H", pl[1:3])[0]
            elif op == 0x0B and h in last_read:  # Read Response
                ah = last_read.pop(h)
                u = att_handles.get((h, ah))
                emit(when, direction, f"ATT read-rsp h={ah:#06x}" + (f" {u[:8]}" if u else ""), pl[1:])
            elif op in (0x12, 0x52, 0x1B, 0x1D) and len(pl) >= 3:
                ah = struct.unpack("<H", pl[1:3])[0]
                name = {0x12: "ATT write", 0x52: "ATT write-cmd", 0x1B: "ATT notify", 0x1D: "ATT indicate"}[op]
                u = att_handles.get((h, ah))
                emit(when, direction, f"{name} h={ah:#06x}" + (f" {u[:8]}" if u else ""), pl[3:])
            continue

        if (h, cid) in rfcomm_cids and len(pl) >= 4:   # RFCOMM frame
            address, control = pl[0], pl[1]
            dlci = address >> 2
            if (control & 0xEF) != 0xEF or dlci == 0:   # only UIH data frames on a data channel
                continue
            if pl[2] & 1:
                flen, off = pl[2] >> 1, 3
            else:
                flen, off = (pl[2] >> 1) | (pl[3] << 7), 4
            if control & 0x10:   # P/F set on UIH = credit byte present
                off += 1
            payload = pl[off:off + flen]
            if payload:
                emit(when, direction, f"SPP dlci={dlci}", payload)

    text = "\n".join(out_lines)
    print(text)
    print(f"\n{len(out_lines)} payloads. Counts: " + ", ".join(f"{d} {k}={n}" for (d, k), n in sorted(counts.items())),
          file=sys.stderr)
    if handle_addr:
        print("Connections seen: " + ", ".join(f"{h:#x}={a}" for h, a in handle_addr.items()), file=sys.stderr)
    if args.out:
        with open(args.out, "w", encoding="utf-8") as f:
            f.write(text + "\n")


if __name__ == "__main__":
    main()
