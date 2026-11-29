import asyncio, time
from bleak import BleakClient
ADDR="DC:0D:30:62:03:54"; N="0000fff1-0000-1000-8000-00805f9b34fb"; W="0000fff2-0000-1000-8000-00805f9b34fb"
buf=bytearray()
async def cmd(c, x, wait, stop_on_prompt=True):
    buf.clear(); t=time.time()
    await c.write_gatt_char(W,(x+"\r").encode(),response=True)
    while time.time()-t<wait and not (stop_on_prompt and b">" in buf): await asyncio.sleep(0.05)
    txt=buf.decode(errors="replace").replace("\r"," | ").strip(" |")
    print(f"{x:8s} {time.time()-t:5.2f}s  {txt[:600] or '(no reply)'}")
async def main():
    async with BleakClient(ADDR,timeout=20) as c:
        await c.start_notify(N,lambda _,d: buf.extend(d))
        for x,w in [("ATZ",4),("ATE0",2),("ATH1",2),("ATSP6",2),("ATDP",2),("0100",8),("ATRV",2),("ATSP7",2),("0100",8)]:
            await cmd(c,x,w)
        await cmd(c,"ATSP6",2)
        await cmd(c,"ATMA",4,stop_on_prompt=False)
        buf.clear(); await c.write_gatt_char(W,b"\r",response=True); await asyncio.sleep(1)
        print("after stop:", buf.decode(errors="replace").replace("\r"," | ")[:200] or "(nothing)")
asyncio.run(main())
