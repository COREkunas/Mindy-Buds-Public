"""Independent CRC/TLV verification of the I004 instruction response marker."""
import argparse
import hashlib
import json
import struct
from pathlib import Path
from build_probe import ROOT
from verify_transfer import frames

p=argparse.ArgumentParser()
p.add_argument('--capture',type=Path,required=True)
p.add_argument('--output',type=Path,required=True)
args=p.parse_args()
summary=json.loads(args.capture.read_text(encoding='utf-8-sig'))
wire=Path(str(args.capture)+'.rx.bin')
decoded=frames(wire,0xfc,0xcc)
replies=[]
for mid,header,payload in decoded:
    if mid != 1 or payload[:3] != bytes.fromhex('440002'): continue
    if header & 0x2000: raise ValueError('Fragmented state reply is not accepted')
    pos=3;properties={}
    while pos<len(payload):
        if pos+3>len(payload):raise ValueError('Truncated TLV header')
        tag,length=struct.unpack_from('<HB',payload,pos);pos+=3
        if tag in properties or pos+length>len(payload):raise ValueError('Duplicate or truncated TLV')
        properties[tag]=payload[pos:pos+length];pos+=length
    replies.append(properties)
if len(replies)!=1:raise ValueError('Expected one complete states reply')
properties=replies[0]
if properties.get(0x7f23)!=b'Galaxy Buds4 Pro' or 0x223 in properties:raise ValueError('I004 instruction marker absent/ambiguous')
if properties.get(550)!=b"Demo's Buds4 Pro":raise ValueError('Unexpected personal name')
if properties.get(514)!=b'\x01':raise ValueError('Both earbuds are not coupled')
report={'capture':str(args.capture),'captured_utc':summary['utc'],'raw_wire_sha256':hashlib.sha256(wire.read_bytes()).hexdigest(),
        'crc_valid_frames':len(decoded),'property_count':len(properties),'tag':'0x7f23','value':properties[0x7f23].decode(),
        'ordinary_full_name_tag_absent':True,'personal_name_unchanged':True,
        'left_battery':properties[520][0],'right_battery':properties[521][0],'coupled':True,
        'modified_instruction_execution_verified':True,
        'scope':'Observed execution of the patched MOVW at 0x10215c9e in the serving earbud application request handler.',
        'limits':['No full-image readback of either earbud.','Not a proof of unrestricted secure-boot bypass, all possible code changes, or recovery from a nonbooting image.','Call audio export is not implemented by I004.']}
args.output.write_text(json.dumps(report,indent=2)+'\n',encoding='utf-8')
print(json.dumps(report,indent=2))
