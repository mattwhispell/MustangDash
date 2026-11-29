import asyncio, time
from bleak import BleakClient
ADDR="DC:0D:30:62:03:54"; N="0000fff1-0000-1000-8000-00805f9b34fb"; W="0000fff2-0000-1000-8000-00805f9b34fb"
buf=bytearray()
def show(b): return b.decode(errors="replace").replace("\r","\r").replace("\n","\n")
async def send(c, raw, wait, label=None):
    buf.clear(); t=time.time()
    await c.write_gatt_char(W,raw,response=True)
    while time.time()-t<wait and b">" not in buf: await asyncio.sleep(0.05)
    print(f"{(label or show(raw)):22s} {time.time()-t:5.2f}s  {show(buf)[:300] or '(no reply)'}  hex={buf.hex(' ')[:120]}")
async def main():
    async with BleakClient(ADDR,timeout=20) as c:
        await c.start_notify(N,lambda _,d: buf.extend(d))
        await send(c,b"ATZ\r",4); await send(c,b"ATSP0\r",2)
        for raw,w in [(b"01 00\r",12),(b"0100\r\n",8),(b"01001\r",8),(b"010C\r",6),(b"01 0C\r",6),
                      (b"0100\n",6),(b"ATSP6\r",2),(b"01 00 1\r",6),(b"ATBD\r",2),(b"ATCS\r",2),(b"ATPPS\r",2),(b"ATWS\r",2),(b"STI\r",2),(b"ATCV1250\r",2)]:
            await send(c,raw,w)
        print("--- passive listen 5s ---")
        buf.clear(); await asyncio.sleep(5); print(show(buf) or "(nothing)")
asyncio.run(main())
