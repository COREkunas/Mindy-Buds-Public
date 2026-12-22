"""Verify the raw R005 reply and decode only its fixed, 16-byte SCO state."""
import argparse
import hashlib
import json
import struct
from pathlib import Path
from verify_transfer import frames


def verify(capture):
    summary = json.loads(capture.read_text(encoding='utf-8-sig'))
    wire = Path(str(capture)+'.rx.bin')
    decoded = frames(wire, 0xfc, 0xcc)
    replies = []
    for mid, header, payload in decoded:
        if mid != 1 or payload[:3] != bytes.fromhex('440002'): continue
        if header & 0x2000: raise ValueError('Fragmented state reply')
        properties = {}; pos = 3
        while pos < len(payload):
            if pos+3 > len(payload): raise ValueError('Truncated TLV header')
            tag, size = struct.unpack_from('<HB',payload,pos); pos += 3
            if tag in properties or pos+size > len(payload): raise ValueError('Duplicate/truncated TLV')
            properties[tag] = payload[pos:pos+size]; pos += size
        replies.append(properties)
    if len(replies) != 1: raise ValueError('Expected one complete states reply')
    props = replies[0]; value = props.get(0x7f24, b'')
    if len(value) != 16 or 0x223 in props or 0x7f23 in props:
        raise ValueError('R005 marker absent, wrong-sized, or ambiguous')
    if props.get(550) != b"Demo's Buds4 Pro" or props.get(514) != b'\x01':
        raise ValueError('Unexpected name or earbuds not coupled')
    for tag in [520,521]:
        if len(props.get(tag,b'')) != 1 or props[tag][0] > 100: raise ValueError('Invalid battery field')
    buffer, ready_word, hz, ramp = struct.unpack('<IIII',value)
    ready = ready_word & 255
    if ready not in (0,1): raise ValueError('Unexpected SCO-ready byte; do not infer an active audio stream')
    return {'capture':str(capture), 'captured_utc':summary['utc'],
            'raw_wire_sha256':hashlib.sha256(wire.read_bytes()).hexdigest(),
            'crc_valid_frames':len(decoded), 'property_count':len(props), 'tag':'0x7f24',
            'raw_state_hex':value.hex(), 'runtime_state_verified':True,
            'left_battery':props[520][0], 'right_battery':props[521][0], 'coupled':True,
            'sco_state':{'shared_resampling_buffer_pointer':f'0x{buffer:08x}',
                         'ready':bool(ready), 'unclassified_padding_hex':value[5:8].hex(),
                         'sample_rate_hz':hz, 'tx_ramp_handle':ramp},
            'audio_exported':False,
            'limits':['These are fixed state words, not audio samples.',
                      'Fields may change during the read; inactive pointers can be stale.',
                      'No pointer was dereferenced and free RAM was not measured.',
                      'SCO inactivity does not establish LE Audio inactivity.']}


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--capture',type=Path,required=True)
    p.add_argument('--output',type=Path,required=True)
    a = p.parse_args()
    report = verify(a.capture)
    a.output.write_text(json.dumps(report,indent=2)+'\n',encoding='utf-8')
    print(json.dumps(report,indent=2))
