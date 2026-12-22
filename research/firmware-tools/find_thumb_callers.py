"""Find direct Thumb BL/B.W candidates, confirming each with Capstone.

Read-only analysis of the pinned stock image. Inline data may still produce
false positives; this is not a function-boundary or reachability analysis.
"""
import argparse
import hashlib
import json
import struct
from audit_image import BASE, ROOT, SOURCE_SHA
from capstone import Cs, CS_ARCH_ARM, CS_MODE_THUMB, CS_MODE_MCLASS


def callers(data, target):
    md = Cs(CS_ARCH_ARM, CS_MODE_THUMB | CS_MODE_MCLASS)
    result = []
    for off in range(28, 3271524, 2):
        a, b = struct.unpack_from('<HH', data, off)
        if a & 0xf800 != 0xf000 or b & 0xd000 not in (0x9000, 0xd000):
            continue
        sign = (a >> 10) & 1
        i1 = 1 ^ ((b >> 13) & 1) ^ sign
        i2 = 1 ^ ((b >> 11) & 1) ^ sign
        delta = (sign << 24) | (i1 << 23) | (i2 << 22) | ((a & 1023) << 12) | ((b & 2047) << 1)
        if sign:
            delta -= 1 << 25
        va = BASE + off - 28
        if va + 4 + delta != target:
            continue
        decoded = list(md.disasm_lite(data[off:off+4], va))
        if len(decoded) != 1:
            continue
        _, size, op, arg = decoded[0]
        if size != 4 or op not in ('bl', 'b.w') or int(arg.lstrip('#'), 0) != target:
            continue
        context_start = max(28, off-24)
        context = [f'{addr:08x} {m:9s} {args}' for addr, _, m, args in
                   md.disasm_lite(data[context_start:off+44], BASE+context_start-28)]
        result.append(dict(address=hex(va), file_offset=off, instruction=op+' '+arg, context=context))
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('target', type=lambda x: int(x, 0))
    parser.add_argument('--out', required=True)
    args = parser.parse_args()
    data = (ROOT/'FOTA_R640XXU0AZD2.bin').read_bytes()
    if hashlib.sha256(data).hexdigest() != SOURCE_SHA:
        raise ValueError('Pinned stock image hash mismatch')
    rows = callers(data, args.target)
    report = dict(target=hex(args.target), source_sha256=SOURCE_SHA,
                  limitation='Direct branch candidates; inline-data false positives and indirect callers are not resolved.',
                  callers=rows)
    (ROOT/args.out).write_text(json.dumps(report, indent=2)+'\n', encoding='utf-8')
    print(json.dumps([dict(address=r['address'],instruction=r['instruction']) for r in rows],indent=2))
