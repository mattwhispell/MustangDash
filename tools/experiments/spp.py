import serial, time
s = serial.Serial("COM13", 38400, timeout=0.1, write_timeout=5)
def cmd(x, wait):
    s.reset_input_buffer(); s.write((x+"\r").encode()); t=time.time(); b=bytearray()
    while time.time()-t<wait:
        b += s.read(256)
        if b">" in b: break
    txt=b.decode(errors="replace").replace("\r"," | ").strip(" |")
    print(f"{x:8s} {time.time()-t:5.2f}s  {txt[:400] or '(no reply)'}")
    return b
time.sleep(1.5)
for x,w in [("ATZ",4),("ATI",2),("ATE0",2),("ATS0",2),("ATH0",2),("ATSP0",2),("0100",15),("ATDP",3),("ATDPN",3),
            ("010C",4),("010D",4),("0105",4),("0142",4),("0902",6),("03",6),("ATSH7E0",2),("221E1C",4),("ATBD",2),("ATCS",2)]:
    cmd(x,w)
s.close()
