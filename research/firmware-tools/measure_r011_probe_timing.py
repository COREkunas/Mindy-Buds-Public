"""Measure the saved Android read-only R011 burst. Never connects to a device.

Times are app socket I/O completion times, not radio airtime. A frame completed
by a coalesced read gets that read's timestamp; byte offsets avoid assumptions
about one read per Bluetooth packet.
"""
import argparse
import json
from pathlib import Path
from verify_transfer import frames
from verify_call_audio_r011_runtime import probe, require


def measure(folder):
    streams = {d: frames(folder / f'wire.{d}.bin', 0xfc, 0xcc) for d in ('tx', 'rx')}
    events = [json.loads(line) for line in (folder / 'wire.events.jsonl').read_text().splitlines()]
    by_direction = {'tx': [], 'rx': []}
    covered = {'tx': 0, 'rx': 0}
    previous = -1
    for e in events:
        d = e['direction']
        require(d in covered and e['elapsed_ns'] >= previous, 'Invalid event direction/order')
        require(e['offset'] == covered[d] and e['bytes'] > 0, 'Noncontiguous event byte ranges')
        previous = e['elapsed_ns']
        covered[d] += e['bytes']
        by_direction[d].append(e)
    for d in covered:
        require(covered[d] == (folder / f'wire.{d}.bin').stat().st_size, 'Events do not cover wire bytes')

    def stamped(d):
        end = 0
        event_index = 0
        for mid, header, payload in streams[d]:
            end += (header & 1023) + 4
            while by_direction[d][event_index]['offset'] + by_direction[d][event_index]['bytes'] < end:
                event_index += 1
            yield mid, header, payload, by_direction[d][event_index]['elapsed_ns']

    requests = list(stamped('tx'))
    commands=[p for _, _, p, _ in requests]
    require(commands[:2]==[b'\x44\x30\x7f']*2 and 3<=len(commands)<=5 and all(p==b'\x44\x35\x7f' for p in commands[2:]),
            'Expected two CAPS and 1..3 probes; no START')
    require(all(mid==1 and not h&0x2000 for mid,h,_,_ in requests), 'Invalid request envelope')
    replies=[]
    for mid,header,p,ns in stamped('rx'):
        if mid==1 and p[:3]==b'\x44\x35\x7f':
            require(not header&0x2000,'Unexpected fragmented probe');probe(p);replies.append(ns)
    require(len(replies)==8*(len(requests)-2),'Eight complete valid frames per probe required')
    rounds=[]
    for i,request in enumerate(requests[2:]):
        start=request[3];group=replies[8*i:8*i+8]
        require(group[0]>=start and group[-1]>start,'Invalid burst timing')
        if i+3<len(requests):require(group[-1]<=requests[i+3][3],'Overlapping probe groups')
        ms=(group[-1]-start)/1e6
        rounds.append(dict(tx_completion_to_each_rx_completion_ms=[(ns-start)/1e6 for ns in group],tx_completion_to_last_rx_completion_ms=ms,effective_payload_bytes_per_second=3840/(ms/1000)))
    result=json.loads((folder/'result.json').read_text())
    passed=result['phase']=='caps_complete' and result['caps_verified']
    require(not passed or len(rounds)==3,'Receiver did not complete all three probes')
    return dict(source=str(folder.resolve()),capture_started=False,rounds=rounds,probe_frames=len(replies),reply_bytes_each=496,
                receiver_full_probe_gate_passed=passed,receiver_full_probe_max_ms=340,expected_probe_rounds=3,
                measurement_scope='Socket I/O completion events, not radio airtime. Receiver gate includes write and parsing. A burst is not a guarantee of sustained audio throughput.')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--phone-session', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    report = measure(args.phone_session)
    args.output.write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps(report, indent=2))
