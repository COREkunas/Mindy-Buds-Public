"""Disassemble a bounded region of the pinned AZD2 image for offline review."""
import argparse
import json
from audit_image import ROOT, BASE, SOURCE_SHA, u32
import hashlib
from capstone import Cs, CS_ARCH_ARM, CS_MODE_THUMB, CS_MODE_MCLASS

p = argparse.ArgumentParser()
p.add_argument('start', type=lambda s: int(s, 0), help='virtual address')
p.add_argument('end', type=lambda s: int(s, 0), help='exclusive virtual address')
p.add_argument('--out')
a = p.parse_args()
d = (ROOT / 'FOTA_R640XXU0AZD2.bin').read_bytes()
assert hashlib.sha256(d).hexdigest() == SOURCE_SHA
assert BASE <= a.start < a.end <= BASE + len(d) - 32
md = Cs(CS_ARCH_ARM, CS_MODE_THUMB | CS_MODE_MCLASS)
md.skipdata = True
lines = []
for addr, size, op, arg in md.disasm_lite(d[a.start-BASE+28:a.end-BASE+28], a.start):
    off = addr - BASE + 28
    h = int.from_bytes(d[off:off+2], 'little')
    pool = None
    if op.startswith('ldr'):
        if h & 0xf800 == 0x4800:
            pool = ((addr+4)&~3) + (h&255)*4
        elif h in (0xf8df, 0xf85f):
            imm = int.from_bytes(d[off+2:off+4], 'little') & 0xfff
            pool = ((addr+4)&~3) + (imm if h == 0xf8df else -imm)
    note = ''
    if pool is not None and BASE <= pool < BASE+len(d)-32:
        val = u32(d, pool-BASE+28)
        note = f' ; [{pool:08x}] = {val:08x}'
        if BASE <= val < BASE + len(d)-32:
            raw = d[val-BASE+28:val-BASE+28+180].split(b'\x00')[0]
            if raw and all(32 <= c < 127 or c in (9,10,13) for c in raw):
                note += ' ' + json.dumps(raw.decode('ascii'))
    lines.append(f'{addr:08x} [{off:08x}] {d[off:off+size].hex():8s} {op:10s} {arg}{note}')
s = '\n'.join(lines) + '\n'
if a.out:
    (ROOT / a.out).write_text(s, encoding='utf-8')
else:
    print(s)
