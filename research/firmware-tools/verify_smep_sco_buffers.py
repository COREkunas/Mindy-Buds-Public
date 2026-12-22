"""Independently verify saved R007 SMEP frames. Descriptor bytes are not audio."""
import argparse
import hashlib
import json
from pathlib import Path
from verify_transfer import frames
from verify_phone_call_probe import decode_frame, sco_buffers


def verify(capture):
    summary=json.loads(capture.read_text(encoding='utf-8-sig'))
    wire=Path(str(capture)+'.rx.bin')
    raw=wire.read_bytes()
    if len(raw)>65536:raise ValueError('State capture exceeds bounded size')
    decoded=frames(wire,0xfc,0xcc)  # validates every frame, including other messages
    replies=[];at=0
    for mid,header,payload in decoded:
        size=(header&1023)+4
        if mid==1 and payload[:3]==b'\x44\x00\x02':
            replies.append(decode_frame(raw[at:at+size]))
        at+=size
    if len(replies)!=1:raise ValueError('Expected exactly one complete states reply')
    props=replies[0];state=sco_buffers(props)
    if props.get(550)!=b"Demo's Buds4 Pro" or props.get(514)!=b'\x01':
        raise ValueError('Unexpected personal name or earbuds not coupled')
    for tag in (520,521):
        if len(props.get(tag,b''))!=1 or props[tag][0]>100:raise ValueError('Invalid battery field')
    return dict(capture=str(capture),captured_utc=summary['utc'],
                raw_wire_sha256=hashlib.sha256(raw).hexdigest(),crc_valid_frames=len(decoded),
                property_count=len(props),runtime_state_verified=True,
                left_battery=props[520][0],right_battery=props[521][0],coupled=True,
                sco_buffers=state,raw_probe_properties={f'{t:04x}':props[t].hex() for t in (0x7f28,0x7f29,0x7f2a)},
                audio_exported=False,
                limits=['Fixed descriptor reads only; the device does not dereference the contained pointers.',
                        'Descriptor bytes may change during the three reads and may outlive stream allocation.',
                        'Partial or unclassified words are preserved in raw properties, not interpreted as pointers.',
                        'The serving request path is verified; per-ear full-image readback and nonbooting recovery are not.'])


if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--capture',type=Path,required=True);p.add_argument('--output',type=Path,required=True)
    a=p.parse_args();report=verify(a.capture)
    a.output.write_text(json.dumps(report,indent=2)+'\n',encoding='utf-8')
    print(json.dumps(report,indent=2))
