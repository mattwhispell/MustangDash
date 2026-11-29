import asyncio, time
from bleak import BleakClient
ADDR="DC:0D:30:62:03:54"; N="0000fff1-0000-1000-8000-00805f9b34fb"; W="0000fff2-0000-1000-8000-00805f9b34fb"
buf=bytearray()
async def cmd(c, x, wait):
    buf.clear(); t=time.time()
    await c.write_gatt_char(W,(x+"\r").encode(),response=True)
    while time.time()-t<wait and b">" not in buf: await asyncio.sleep(0.05)
    txt=buf.decode(errors="replace").replace("\r"," | ").strip(" |")
    print(f"{x:8s} {time.time()-t:5.2f}s  {txt or '(no reply)'}")
async def main():
    async with BleakClient(ADDR,timeout=20) as c:
        await c.start_notify(N,lambda _,d: buf.extend(d))
        for x,w in [("ATZ",4),("ATE0",2),("ATS0",2),("ATH0",2),("ATSP0",2),("0100",15),("ATDP",3),("ATDPN",3),
                    ("0120",4),("0140",4),("010C",4),("010D",4),("0105",4),("0142",4),("0902",6),("ATSH7E0",2),("221E1C",4),("03",5)]:
            await cmd(c,x,w)
asyncio.run(main())
