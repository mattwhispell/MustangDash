import socket, time
ADDR="DC:0D:30:62:03:54"
s=None
for ch in (1,2,3,4,5):
    try:
        s=socket.socket(socket.AF_BLUETOOTH, socket.SOCK_STREAM, socket.BTPROTO_RFCOMM)
        s.settimeout(8); s.connect((ADDR,ch)); print("connected on channel",ch); break
    except Exception as e:
        print("channel",ch,"->",e); s.close(); s=None
if not s: raise SystemExit
s.settimeout(0.1)
def cmd(x,wait):
    b=bytearray()
    try:
        while True: s.recv(1024)
    except Exception: pass
    s.send((x+"\r").encode()); t=time.time()
    while time.time()-t<wait:
        try: b+=s.recv(1024)
        except socket.timeout: pass
        if b">" in b: break
    print(f"{x:8s} {time.time()-t:5.2f}s  {b.decode(errors='replace').replace(chr(13),' | ').strip(' |')[:400] or '(no reply)'}")
time.sleep(1)
for x,w in [("ATZ",4),("ATI",2),("ATE0",2),("ATS0",2),("ATH0",2),("ATSP0",2),("0100",15),("ATDP",3),("ATDPN",3),
            ("010C",4),("010D",4),("0105",4),("0142",4),("0902",6),("03",6),("ATSH7E0",2),("221E1C",4),("ATBD",2),("ATCS",2)]:
    cmd(x,w)
s.close()
