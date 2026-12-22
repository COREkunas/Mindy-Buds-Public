"""Independently audit saved R011 PC or phone preflight. No device writes."""
import argparse
import binascii
import json
import math
import struct
from pathlib import Path
from verify_transfer import frames


def require(condition, message):
    if not condition:
        raise ValueError(message)


def wire(raw):
    require(raw[0] == 0xfc and raw[-1] == 0xcc, 'SMEP delimiters')
    h = struct.unpack_from('<H', raw, 1)[0]
    require((h & 1023) == len(raw) - 4 and not h & 0x2000, 'SMEP size/fragment flag')
    require(binascii.crc_hqx(raw[3:-3], 0) == struct.unpack_from('<H', raw, len(raw)-3)[0], 'SMEP CRC')
    require(raw[3] == 1, 'Expected SMEP command')
    return raw[4:-3]


def reply(p, prop, size):
    require(len(p) == 17+size and p[:5] == b'\x44'+struct.pack('<H', prop)+b'\0\2', 'Unexpected property/status/version/length')
    require(struct.unpack_from('<IIHH', p, 5) == (0, 0, size, 0), 'Unexpected envelope')
    return p[17:]


def caps(p):
    magic, clock, free, context, seconds, reserve = struct.unpack('<6I', reply(p, 0x7f30, 24))
    require((magic, context, seconds, reserve) == (0x31313052, 9544, 5, 12288), 'R011 marker/memory/duration contract')
    return dict(clock_ms=clock, heap_free_bytes=free, context_bytes=context)


def probe(p):
    require(reply(p, 0x7f35, 480) == b'\x5a'+bytes(478)+b'\xa5', '496-byte transport probe content')


def main():
    parser = argparse.ArgumentParser()
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument('--pc-caps', type=Path)
    source.add_argument('--phone-session', type=Path)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    report = dict(profile='R011', capture_started=False, actual_call_audio_obtained=False,
                  physical_ram_allocation_verified=False, per_ear_execution_independently_verified=False)
    if args.pc_caps:
        saved = json.loads(args.pc_caps.read_text(encoding='utf-8-sig'))
        require(saved['error'] is None and saved['capture_started'] is False, 'PC collector did not finish cleanly')
        require(len(saved['replies']) == 2, 'Two CAPS samples required')
        rows = [caps(wire(bytes.fromhex(r['raw_hex']))) for r in saved['replies']]
        for raw, parsed in zip(saved['replies'], rows):
            require(all(raw[k] == v for k,v in parsed.items()), 'Collector/wire mismatch')
        require(len(saved['transport_probe_frames'])==24, '24 probe frames required')
        for raw in saved['transport_probe_frames']:probe(wire(bytes.fromhex(raw)))
        rounds=saved['transport_probe_rounds']
        require(len(rounds)==3,'Three PC probe rounds required')
        for k,round_ in enumerate(rounds):
            require(round_['raw_frames']==saved['transport_probe_frames'][k*8:k*8+8], 'Probe grouping mismatch')
            require(math.isfinite(round_['elapsed_ms']) and round_['elapsed_ms']>0, 'Invalid probe time')
        longest=max(round_['elapsed_ms'] for round_ in rounds)
        require(abs(longest-saved['burst_probe_elapsed_ms'])<0.001, 'Probe duration report mismatch')
        require(saved['burst_rate_check_passed']==(longest<=340),'Probe gate report mismatch')
        host = saved['host_delta_ms']
        delta = (rows[1]['clock_ms'] - rows[0]['clock_ms']) & 0xffffffff
        require(math.isfinite(host) and 0 < host <= 2500 and host*.75 <= delta <= host*1.25, 'Hardware timer differs from host')
        require(delta == saved['device_delta_ms'], 'Clock report mismatch')
        report.update(source=str(args.pc_caps.resolve()), observed_utc=saved['utc'], transport='PC SMEP',
                      hardware_timer_verified=True, host_delta_ms=host, device_delta_ms=delta, verified_crc16_frames=26, burst_probe_elapsed_ms=saved['burst_probe_elapsed_ms'], burst_rate_check_passed=saved['burst_rate_check_passed'])
    else:
        folder = args.phone_session
        saved = json.loads((folder/'result.json').read_text(encoding='utf-8-sig'))
        require(saved['phase']=='caps_complete' and saved['caps_only'] and saved['caps_verified'] and not saved['wav'] and saved['stop_reason'] is None, 'Phone preflight did not complete')
        tx, rx = frames(folder/'wire.tx.bin', 0xfc, 0xcc), frames(folder/'wire.rx.bin', 0xfc, 0xcc)
        expected = [b'\x44\x30\x7f', b'\x44\x30\x7f', b'\x44\x35\x7f', b'\x44\x35\x7f', b'\x44\x35\x7f']
        require([p for mid,h,p in tx] == expected and all(mid == 1 and not h & 0x2000 for mid,h,p in tx), 'Unexpected phone commands; no START permitted')
        rows = []; probes = 0
        for mid,h,p in rx:
            if mid != 1 or p[:1] != b'\x44' or len(p)<3:
                continue
            prop = struct.unpack_from('<H',p,1)[0]
            require(not h & 0x2000, 'Fragmented capture response')
            if prop == 0x7f30: rows.append(caps(p))
            elif prop == 0x7f35: probe(p);probes += 1
        require(len(rows)==2 and probes==24, 'Two R011 CAPS and 24 transport probes required')
        delta = (rows[1]['clock_ms'] - rows[0]['clock_ms']) & 0xffffffff
        require(500 <= delta <= 3125, 'Phone clock samples outside receiver tolerance')
        report.update(source=str(folder.resolve()), observed_utc=saved['utc'], transport='Android SMEP',
                      hardware_timer_verified_by_receiver=True, burst_rate_gate_verified_by_receiver=True, burst_maximum_ms=340, probe_rounds=3, device_delta_ms=delta,
                      verified_crc16_frames=len(tx)+len(rx), tx_commands=['CAPS','CAPS','TRANSPORT_PROBE','TRANSPORT_PROBE','TRANSPORT_PROBE'])
    minimum = min(r['heap_free_bytes'] for r in rows)
    report.update(r011_instruction_execution_verified=True, transport_probe_verified=True, reply_bytes=496,
                  caps=rows, context_bytes=9544, allocation_threshold_bytes=21864,
                  heap_sufficient_at_observation=minimum>=21864, minimum_available_above_threshold_bytes=minimum-21864,
                  scope='Responding group endpoint, idle SMEP only. Probe is synthetic and does not allocate a capture context; call-time throughput and PCM remain unverified.')
    args.output.write_text(json.dumps(report,indent=2)+'\n',encoding='utf-8')
    print(json.dumps(report,indent=2))


if __name__ == '__main__':
    main()
