#!/usr/bin/env python3
"""Pulls streamed Innova live values (DA 46 frames) out of a MustangDash session log into a CSV
(t_ms,pid,data hex) for DriveReplayTest. Usage: python tools/log_extract.py session_X.txt out.csv
The CSV holds only PID values (no VIN), but keep car logs out of the repo anyway."""
import sys, re, os, glob
# Extract streamed values (DA 46 .. 01 pid data) with timestamps from session logs -> CSV t_ms,pid,A,B
def frames(path):
    buf=b''
    for line in open(path, encoding='utf-8', errors='replace'):
        m = re.match(r'(\d{4}-\d\d-\d\d) (\d\d):(\d\d):(\d\d)\.(\d{3})  RX ([0-9A-F ]+)$', line.rstrip('\n'))
        if not m: continue
        t = ((int(m.group(2))*60+int(m.group(3)))*60+int(m.group(4)))*1000+int(m.group(5))
        buf += bytes(int(x,16) for x in m.group(6).split())
        while True:
            i = 0
            while i < len(buf) and buf[i] not in (0xDA,0xDD): i+=1
            buf = buf[i:]
            if len(buf) < 4: break
            ln = buf[2] | (buf[3]<<8)
            if ln > 4096: buf=buf[1:]; continue
            tot = 4+ln+1
            if len(buf) < tot: break
            if sum(buf[:tot-1]) & 0xFF != buf[tot-1]: buf=buf[1:]; continue
            f = buf[:tot]; buf = buf[tot:]
            yield t, f
out = sys.argv[2]
with open(out,'w') as o:
    o.write('t_ms,pid,data\n')
    for t,f in frames(sys.argv[1]):
        if f[0]==0xDA and f[1]==0x46 and len(f)>=7 and f[4]==1:
            o.write('%d,%02X,%s\n'%(t,f[5],' '.join('%02X'%b for b in f[6:-1])))
