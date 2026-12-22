"""Audit saved compact-profile CAPS/probe frames. Never opens a device connection."""
import argparse
import hashlib
import json
import math
import struct
from pathlib import Path
from verify_transfer import frames
from verify_call_audio_r011_runtime import require, wire, reply, probe


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('profile', choices=['R012', 'R013', 'R014', 'R015', 'R016', 'R017', 'R018'])
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument('--pc-caps', type=Path)
    source.add_argument('--phone-session', type=Path)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    folder = Path(__file__).resolve().parents[1] / 'call-audio' / args.profile.lower()
    manifest = json.loads((folder / 'manifest.json').read_text())
    require(hashlib.sha256((folder / manifest['output_name']).read_bytes()).hexdigest() == manifest['output_sha256'], 'Candidate hash changed')
    config = manifest['build_config']
    window=config['window']
    count = manifest['receiver_probe_rounds']
    gate = manifest['probe_maximum_ms']
    magic = int.from_bytes(args.profile.encode('ascii'), 'little')

    def caps(payload):
        tag, clock, free, context, seconds, reserve = struct.unpack('<6I', reply(payload, 0x7f30, 24))
        require((tag, context, seconds, reserve) == (magic, config['context'], config['seconds'], 12288), 'Profile marker/memory/duration mismatch')
        return dict(clock_ms=clock, heap_free_bytes=free, context_bytes=context)

    report = dict(profile=args.profile, candidate_sha256=manifest['output_sha256'],
                  capture_started=False, actual_call_audio_obtained=False,
                  physical_ram_allocation_verified=False, per_ear_execution_independently_verified=False)
    if args.pc_caps:
        saved = json.loads(args.pc_caps.read_text(encoding='utf-8-sig'))
        require(saved['error'] is None and saved['capture_started'] is False and saved['profile'] == args.profile, 'PC collector failed or unexpected profile')
        require(len(saved['replies']) == 2, 'Two CAPS samples required')
        rows = [caps(wire(bytes.fromhex(x['raw_hex']))) for x in saved['replies']]
        for parsed, original in zip(rows, saved['replies']):
            require(all(original[k] == v for k, v in parsed.items()), 'Collector/wire CAPS mismatch')
        if count:
            raw_frames = saved['transport_probe_frames']
            rounds = saved['transport_probe_rounds']
            require(len(raw_frames) == count * window and len(rounds) == count, 'Probe frame/round count')
            for raw in raw_frames:
                probe(wire(bytes.fromhex(raw)))
            for i, item in enumerate(rounds):
                require(item['raw_frames'] == raw_frames[i*window:(i+1)*window], 'Probe grouping mismatch')
                require(math.isfinite(item['elapsed_ms']) and item['elapsed_ms'] > 0, 'Invalid elapsed probe time')
            longest = max(x['elapsed_ms'] for x in rounds)
            require(abs(longest - saved['burst_probe_elapsed_ms']) < 0.001, 'Probe timing mismatch')
            require(saved['burst_rate_check_passed'] == (longest <= gate), 'Probe gate mismatch')
            report.update(transport_probe_verified=True, burst_probe_elapsed_ms=longest,
                          probe_rounds_ms=[x['elapsed_ms'] for x in rounds], burst_rate_check_passed=longest <= gate)
        host = saved['host_delta_ms']
        delta = (rows[1]['clock_ms'] - rows[0]['clock_ms']) & 0xffffffff
        require(math.isfinite(host) and 0 < host <= 2500 and host*.75 <= delta <= host*1.25, 'Hardware timer differs from host')
        require(delta == saved['device_delta_ms'], 'Clock report mismatch')
        report.update(source=str(args.pc_caps.resolve()), observed_utc=saved['utc'], transport='PC SMEP',
                      hardware_timer_verified=True, host_delta_ms=host, device_delta_ms=delta,
                      verified_crc16_frames=2+count*window)
    else:
        session = args.phone_session
        saved = json.loads((session / 'result.json').read_text(encoding='utf-8-sig'))
        reserve = args.profile=='R018' and saved['phase']=='reserve_complete'
        require((reserve or saved['phase']=='caps_complete') and saved['caps_only'] and saved['caps_verified'] and not saved['wav'] and saved['stop_reason'] is None, 'Phone preflight did not complete')
        tx = frames(session / 'wire.tx.bin', 0xfc, 0xcc)
        rx = frames(session / 'wire.rx.bin', 0xfc, 0xcc)
        expected = [b'\x44\x30\x7f']*2 + [b'\x44\x35\x7f']*count
        if reserve:
            attempts=len(tx)-len(expected)-1
            require(1<=attempts<=3,'Unexpected reservation count')
            expected += [b'\x44\x34\x7f\x50']*attempts+[b'\x44\x30\x7f']
        statuses=[]
        require([p for mid,h,p in tx] == expected and all(mid == 1 and not h & 0x2000 for mid,h,p in tx), 'Unexpected phone commands; no START permitted')
        rows, probes = [], 0
        for mid, header, payload in rx:
            if mid != 1 or len(payload) < 3 or payload[:1] != b'\x44':
                continue
            prop = struct.unpack_from('<H', payload, 1)[0]
            require(not header & 0x2000, 'Fragmented reply')
            if prop == 0x7f30:
                rows.append(caps(payload))
            elif prop==0x7f34 and reserve:
                require(payload[3] in (0,3),'Reservation error')
                statuses.append(payload[3])
                reply(payload[:3]+b'\0'+payload[4:],0x7f34,0)
            elif prop == 0x7f35:
                probe(payload)
                probes += 1
        if reserve:
            require(statuses==[3]*(attempts-1)+[0],'Reservation not confirmed')
            require(rows[-1]['heap_free_bytes']==saved['reserved_free_bytes'],'Heap mismatch')
            report.update(physical_ram_allocation_verified=True,reservation_attempts=attempts,free_after_reservation=saved['reserved_free_bytes'])
        require(len(rows) == (3 if reserve else 2) and probes == count*window, 'Phone CAPS/probe count')
        delta = (rows[1]['clock_ms'] - rows[0]['clock_ms']) & 0xffffffff
        require(500 <= delta <= 3125, 'Phone clock samples outside receiver tolerance')
        report.update(source=str(session.resolve()), observed_utc=saved['utc'], transport='Android SMEP',
                      hardware_timer_verified_by_receiver=True, burst_rate_gate_verified_by_receiver=bool(count),
                      transport_probe_verified=bool(count), device_delta_ms=delta, verified_crc16_frames=len(tx)+len(rx))
    minimum = min(x['heap_free_bytes'] for x in rows[:2])
    threshold = config['context'] + 12288 + 32
    report.update(instruction_execution_verified=True, caps=rows, context_bytes=config['context'],
                  probe_maximum_ms=gate, allocation_threshold_bytes=threshold,
                  heap_sufficient_at_observation=minimum >= threshold,
                  minimum_available_above_threshold_bytes=minimum-threshold,
                  scope='Responding group endpoint only. CAPS/probes do not allocate the recording context or prove call audio, per-ear execution, long-term heap headroom or recovery.')
    if report['physical_ram_allocation_verified']:
        report['scope']='Same-link PREPARE acknowledged before START, post-reservation CAPS verified. No call recorded. First allocation threshold applies only before the buffer exists.'
    args.output.write_text(json.dumps(report, indent=2)+'\n', encoding='utf-8')
    print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
