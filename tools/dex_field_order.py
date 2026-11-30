"""
Recover the declaration (wire) order of a class's fields from a vdex-extracted, quickened dex.

dexdump lists instance fields alphabetically. The constructor stores them in declaration order with
iput-object-quick <offset>; ART lays out same-type reference fields by name, so sorting the offsets maps
them back to names. Used for the Dynavin Str* message structs (docs/dynavin-mcu-protocol.md).

    dexdump -d Dnv_CanLog_4.dex > dis.txt
    py -3.12 -I tools/dex_field_order.py dis.txt com/dnv/protocol/defined/Public_Str_Can/StrAirInfo

Read-only: this only parses a text file.
"""
import sys,re
dis=open(sys.argv[1],encoding='utf-8',errors='replace').read().splitlines()
cls=sys.argv[2]
# instance field names (dexdump lists them sorted = dex field index order)
start=[i for i,l in enumerate(dis) if l.strip()==f"Class descriptor  : 'L{cls};'"][0]
names=[];types=[]
i=start
while 'Instance fields' not in dis[i]: i+=1
while 'Direct methods' not in dis[i]:
    m=re.search(r"name\s+: '([^']+)'",dis[i]); t=re.search(r"type\s+: '([^']+)'",dis[i])
    if m: names.append(m.group(1))
    if t: types.append(t.group(1))
    i+=1
# constructor bytes
j=[k for k in range(start,len(dis)) if '.<init>:()V' in dis[k] and cls.split('/')[-1] in dis[k]][0]
words=[]
k=j+1
while k<len(dis) and re.match(r'^[0-9a-f]{6}: ',dis[k]):
    hexpart=dis[k][8:47].split('|')[0].split()
    words+= [int(w[2:4]+w[0:2],16) for w in hexpart]   # little-endian 16-bit units
    k+=1
offs=[]
for n,w in enumerate(words):
    if (w & 0xFF)==0xE8 and n+1<len(words): offs.append(words[n+1])
uniq=[]
[uniq.append(o) for o in offs if o not in uniq]
srt=sorted(uniq)
byoff={o:names[srt.index(o)] if srt.index(o)<len(names) else '?' for o in uniq}
print(len(names),'fields;',len(uniq),'assignments')
print(' -> '.join(f"{byoff[o]}" for o in uniq))
