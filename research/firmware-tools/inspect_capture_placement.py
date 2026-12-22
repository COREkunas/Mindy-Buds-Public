"""Static references only. Does not access or modify a device."""
import json,struct,hashlib
from audit_image import ROOT,BASE,SOURCE_SHA
from capstone import Cs,CS_ARCH_ARM,CS_MODE_THUMB,CS_MODE_MCLASS
d=(ROOT/'FOTA_R640XXU0AZD2.bin').read_bytes();assert hashlib.sha256(d).hexdigest()==SOURCE_SHA
def addr(i):return i-28+BASE
def refs(v):
 p=struct.pack('<I',v);return [hex(addr(i)) for i in range(28,len(d)-4,2) if d[i:i+4]==p]
def string(v):return d[v-BASE+28:].split(b'\0')[0].decode('ascii','replace')
table=[]
for v in range(0x1038d4ec,0x1038d4ec+33*8,8):
 name,fn=struct.unpack_from('<II',d,v-BASE+28);table.append(dict(name=string(name),fn=hex(fn),entry=hex(v+4)))
lo,hi=0x100a0088,0x100a11bc
ptrs=[]
for i in range(28,len(d)-4,2):
 v=struct.unpack_from('<I',d,i)[0]
 if lo<=v<hi:ptrs.append(dict(at=hex(addr(i)),value=hex(v)))
md=Cs(CS_ARCH_ARM,CS_MODE_THUMB|CS_MODE_MCLASS);calls=[]
for i in range(28,3271524,2):
 h=struct.unpack_from('<H',d,i)[0]
 if h&0xf800!=0xf000:continue
 for ins in md.disasm(d[i:i+4],addr(i),count=1):
  if ins.mnemonic in ('bl','b.w') and ins.op_str.startswith('#0x'):
   target=int(ins.op_str[1:],16)
   if lo<=target<hi and not lo<=ins.address<hi:calls.append(dict(at=hex(ins.address),target=hex(target),kind=ins.mnemonic))
timers=[]
start=0
while (start:=d.find(b'hal_sys_timer',start))>=0:
 end=d.find(b'\0',start);s=d[start:end].decode('ascii','replace')
 timers.append(dict(address=hex(addr(start)),text=s[:180],refs=refs(addr(start))));start=end+1
r=dict(debug_table=table,incoming_pointers=ptrs,incoming_direct_calls=calls,state_pointer_refs=refs(0x20052808),nearby_global_refs={hex(v):refs(v) for v in range(0x20052800,0x20052814,4)},timers=timers)
(ROOT/'call-audio/placement-references.json').write_text(json.dumps(r,indent=2)+'\n');print(json.dumps(r,indent=2))
