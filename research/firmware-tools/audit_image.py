"""Offline R640 image inventory. Never talks to a device or executes its code."""
import argparse
import hashlib
import json
import re
import struct
import sys
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools' / 'pydeps'))
from capstone import Cs, CS_ARCH_ARM, CS_MODE_THUMB, CS_MODE_MCLASS

BASE = 0x10020000
SOURCE_SHA = 'b91289cd445449485087aa380559eea167e5c0009ecdb912139d11212e02749f'

def u32(data, offset):
    return struct.unpack_from('<I', data, offset)[0]

def strings(data):
    return [(m.start(), m.group().decode('ascii')) for m in re.finditer(rb'[\x20-\x7e]{6,256}', data)]

def crc(data):
    return zlib.crc32(data) & 0xffffffff

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--image', type=Path, default=ROOT / 'FOTA_R640XXU0AZD2.bin')
    ap.add_argument('--out', type=Path, default=ROOT / 'firmware-analysis-v2')
    args = ap.parse_args()
    data = args.image.read_bytes()
    if hashlib.sha256(data).hexdigest() != SOURCE_SHA:
        raise ValueError('This analysis profile is pinned to the unmodified AZD2 image')
    magic, total, count = struct.unpack_from('<III', data)
    if magic != 0xcafecafe or total != len(data) or count != 1:
        raise ValueError('Unexpected image layout')
    segid, declared, offset, size = struct.unpack_from('<IIII', data, 12)
    segment = data[offset:offset+size]
    if offset + size != len(data) - 4:
        raise ValueError('Unexpected trailing data')
    args.out.mkdir(parents=True, exist_ok=True)
    allstrings = strings(data)
    candidates = [(p,t) for p,t in allstrings if re.search(
        r'(?i)(TwaFota|TwfFota|Fota|boot_info|bootinfo|rollback|recovery|'
        r'sanity.?crc|CRC32_OF_IMAGE|Computed CRC32|NORMAL_BOOT|secure.?boot|'
        r'verify.{0,15}sign|signature|boot_check|BOOTMODE|build=R640|TwaLog|TwfLogDump|'
        r'ota_common_fw_data|final image programming|_update_boot_info)',t)]
    candidate_rows = []
    references = {}
    for p,t in candidates:
        addr = BASE + p - offset
        needle = struct.pack('<I',addr)
        refs = [m.start() for m in re.finditer(re.escape(needle), data) if m.start()%4 == 0]
        candidate_rows.append({'file_offset':p,'address':hex(addr),'text':t,'literal_pool_offsets':refs})
        for ref in refs:
            references.setdefault(ref, []).append(t)
    # Decode literal-load addressing directly, then render instruction context.
    # This is a candidate xref pass, not a full CFG or a guarantee of execution.
    loads = []
    for p in range(offset+16, min(3271524,len(data)-4),2):
        h = struct.unpack_from('<H',data,p)[0]
        literal = None
        if h & 0xf800 == 0x4800:
            literal = ((p+4)&~3) + ((h&255)*4)
        elif h in (0xf8df,0xf85f):
            imm = struct.unpack_from('<H',data,p+2)[0]&0xfff
            literal = ((p+4)&~3) + (imm if h==0xf8df else -imm)
        if literal in references:
            loads.append({'file_offset':p,'address':hex(BASE+p-offset),
                          'pool_offset':literal,'strings':references[literal]})
    md = Cs(CS_ARCH_ARM, CS_MODE_THUMB|CS_MODE_MCLASS)
    md.skipdata = True
    asm = []
    for item in loads:
        p=item['file_offset']; start=max(offset+16,p-64); end=p+128
        asm.append('\n; XREF '+json.dumps(item)+'\n')
        for addr,length,mnemonic,operands in md.disasm_lite(data[start:end],BASE+start-offset):
            asm.append(f'{addr:08x} [{addr-BASE+offset:08x}] {mnemonic:10s} {operands}\n')
    (args.out/'candidate-xrefs.asm').write_text(''.join(asm),encoding='utf-8')
    (args.out/'candidate-strings.json').write_text(json.dumps(candidate_rows,indent=2),encoding='utf-8')
    sanity = []
    for p,t in allstrings:
        marker = re.fullmatch(r'CRC32_OF_IMAGE=0x([0-9A-Fa-f]{8})', t)
        if marker:
            expected=int(marker.group(1),16)
            sanity.append({'file_offset':p,'expected':hex(expected),
                'crc_segment_before_marker':hex(crc(data[offset:p])),
                'crc_segment_after_magic_before_marker':hex(crc(data[offset+4:p])),
                'crc_segment_through_prefix':hex(crc(data[offset:p+17])),
                'through_prefix_matches':crc(data[offset:p+17]) == expected,
                'text':t})
    report={
        'source_sha256':SOURCE_SHA,'image_base_hypothesis':hex(BASE),
        'container':{'size':len(data),'segment_id':segid,'offset':offset,'segment_size':size,
          'segment_declared_crc32':hex(declared),'segment_calculated_crc32':hex(crc(segment)),
          'file_trailer':hex(u32(data,len(data)-4)),
          'crc_file_excluding_trailer':hex(crc(data[:-4])),
          'crc_segment_excluding_last_four':hex(crc(segment[:-4]))},
        'header':{'magic':hex(u32(segment,0)),'word4':hex(u32(segment,4)),
          'word8':hex(u32(segment,8)),'build_info_pointer':hex(u32(segment,12))},
        'sanity_crc_markers':sanity,'candidate_count':len(candidate_rows),
        'candidate_literal_loads':loads,
        'limits':['Application image only; no proof of boot ROM or external loader policy',
          'Candidate literal references may include data interpreted as instructions',
          'Header version 5 security semantics are not established by older BES SDK headers']
    }
    (args.out/'image-audit.json').write_text(json.dumps(report,indent=2),encoding='utf-8')
    print(json.dumps({k:v for k,v in report.items() if k!='candidate_literal_loads'},indent=2))
    print('Candidate literal loads:',len(loads))

if __name__=='__main__':
    main()
