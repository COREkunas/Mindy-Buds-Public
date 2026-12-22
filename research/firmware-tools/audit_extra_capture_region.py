"""Conservative static candidate-region xrefs; analysis only, never authorizes placement.
Halfword scans may decode literal pools as instructions. Every incoming candidate
must be reviewed; absence of static pointers does not rule out computed calls.
"""
import hashlib,json,struct
from audit_image import ROOT,BASE,SOURCE_SHA
from capstone import Cs,CS_ARCH_ARM,CS_MODE_THUMB,CS_MODE_MCLASS

data=(ROOT/'FOTA_R640XXU0AZD2.bin').read_bytes();assert hashlib.sha256(data).hexdigest()==SOURCE_SHA
lo,hi=0x1009f974,0x100a0084
def va(i):return i-28+BASE
def string(v):
    if BASE<=v<BASE+len(data)-32:
        b=data[v-BASE+28:v-BASE+28+150].split(b'\0')[0]
        if b and all(32<=x<127 for x in b):return b.decode('ascii')
    return None
ptrs=[]
for off in range(28,len(data)-4,2):
    value=struct.unpack_from('<I',data,off)[0]
    if lo<=value<hi:
        around=[]
        for delta in range(-16,17,4):
            v=struct.unpack_from('<I',data,off+delta)[0];s=string(v)
            if s:around.append(dict(at=hex(va(off+delta)),string=s))
        ptrs.append(dict(at=hex(va(off)),value=hex(value),outside=not lo<=va(off)<hi,nearby_strings=around))
md=Cs(CS_ARCH_ARM,CS_MODE_THUMB|CS_MODE_MCLASS);incoming=[];outgoing=[]
for off in range(28,3271524,2):
    at=va(off);h=struct.unpack_from('<H',data,off)[0]
    if not (h&0xf800==0xf000 or (lo-2048<=at<hi+2048 and h&0xf000 in (0xd000,0xe000))):continue
    for ins in md.disasm(data[off:off+4],at,count=1):
        if ins.mnemonic in ('bl','b.w','b','beq','bne','bhs','blo','bge','blt','bgt','ble','bhi','bls') and ins.op_str.startswith('#0x'):
            target=int(ins.op_str[1:],16);row=dict(at=hex(at),target=hex(target),kind=ins.mnemonic,bytes=bytes(ins.bytes).hex())
            if lo<=target<hi and not lo<=at<hi:incoming.append(row)
            elif lo<=at<hi and not lo<=target<hi:outgoing.append(row)
out=dict(source_sha256=SOURCE_SHA,region_start=hex(lo),region_end=hex(hi),bytes=hi-lo,
         status='UNREVIEWED_ANALYSIS_ONLY_NOT_A_FREE_REGION',pointers=ptrs,incoming_branch_candidates=incoming,outgoing_branch_candidates=outgoing)
path=ROOT/'call-audio/overnight-20261112/extra-region-audit.json';path.write_text(json.dumps(out,indent=2)+'\n')
print(json.dumps(dict(file=str(path),bytes=hi-lo,external_pointers=sum(p['outside'] for p in ptrs),incoming_candidates=len(incoming)),indent=2))

