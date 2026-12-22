"""Independent saved-wire verification after the uploader has closed its files."""
import argparse
import binascii
import hashlib
import json
import re
import struct
from pathlib import Path
from build_probe import ROOT, OUTPUT_NAME, SEGMENT_START, SEGMENT_SIZE


def frames(path, start_marker=0xfd, end_marker=0xdd):
    data = path.read_bytes()
    pos = 0
    result = []
    while pos < len(data):
        if data[pos] != start_marker or len(data)-pos < 7:
            raise ValueError(f'Invalid/incomplete frame at {pos} in {path.name}')
        header = struct.unpack_from('<H', data, pos+1)[0]
        size = header & 0x3ff
        end = pos+4+size
        if size < 3 or end > len(data) or data[end-1] != end_marker:
            raise ValueError(f'Bad frame length/end at {pos} in {path.name}')
        if binascii.crc_hqx(data[pos+3:end-3], 0) != struct.unpack_from('<H', data, end-3)[0]:
            raise ValueError(f'CRC16 mismatch at {pos} in {path.name}')
        result.append((data[pos+3],header,data[pos+4:end-3]))
        pos = end
    return result


def main():
    p = argparse.ArgumentParser()
    p.add_argument('--run', type=Path, required=True)
    p.add_argument('--post-probe', type=Path)
    p.add_argument('--trace', type=Path)
    p.add_argument('--manifest', type=Path,default=ROOT/'offline-probe/manifest.json')
    p.add_argument('--name-read',type=Path)
    p.add_argument('--output',type=Path,help='Keep a separate verification snapshot instead of replacing the run summary')
    a = p.parse_args()
    manifest = json.loads(a.manifest.read_text())
    image = (a.manifest.parent/manifest['output_name']).read_bytes()
    if hashlib.sha256(image).hexdigest() != manifest['output_sha256']:
        raise ValueError('Candidate differs from its recorded hash')
    expected = image[SEGMENT_START:SEGMENT_START+SEGMENT_SIZE]
    tx, rx = frames(a.run/'wire.tx.bin'), frames(a.run/'wire.rx.bin')
    coverage = bytearray(SEGMENT_SIZE)
    total = 0
    parts = 0
    last_markers = 0
    for mid,header,payload in tx:
        if mid != 189:
            continue
        if header & 0x3000 != 0x3000 or len(payload) < 5:
            raise ValueError('Invalid firmware data flags/header')
        raw_offset = struct.unpack_from('<I',payload)[0]
        offset = raw_offset & 0x7fffffff
        content = payload[4:]
        end = offset+len(content)
        if end > SEGMENT_SIZE or content != expected[offset:end]:
            raise ValueError(f'Transmitted bytes differ from candidate at {offset}')
        last = not raw_offset & 0x80000000
        if last != (end == SEGMENT_SIZE):
            raise ValueError('Invalid last-fragment marker')
        last_markers += int(last)
        coverage[offset:end] = b'\x01'*len(content)
        total += len(content)
        parts += 1
    device_results = [dict(id=mid,payload_hex=payload.hex()) for mid,_,payload in rx if mid in (185,187,190)]
    accepted = any((mid==185 and len(payload)>=2 and payload[:2]==b'\x00\x00') or
                   (mid==190 and len(payload)>=3 and payload[:3]==b'\x01\x00\x00')
                   for mid,_,payload in rx)
    report = {
        'candidate_sha256':manifest['output_sha256'], 'tx_crc_valid_frames':len(tx),
        'rx_crc_valid_frames':len(rx),'data_frames':parts,'transmitted_data_bytes':total,
        'unique_segment_bytes':sum(coverage),'expected_segment_bytes':SEGMENT_SIZE,
        'complete_exact_candidate_transmitted':all(coverage) and last_markers>0,
        'last_fragment_markers':last_markers,'device_reported_transfer_success':accepted,
        'device_results':device_results,'post_reboot_versions':[],
        'both_earbuds_report_AZD2':False,'post_status':None,'runtime_probe_observed':False,
        'runtime_probe_lines':[], 'recovery_tested':False,
    }
    if a.post_probe:
        for mid,_,payload in frames(a.post_probe/'wire.rx.bin'):
            if mid==104:
                report['post_reboot_versions']=[x.decode() for x in re.findall(rb'R640[A-Z0-9]{8}',payload)]
            if mid==97 and len(payload)>=8:
                report['post_status']={'left_battery':payload[2],'right_battery':payload[3],'coupled':bool(payload[4])}
            if mid==96 and len(payload)>=7:
                report['post_status']={'left_battery':payload[1],'right_battery':payload[2],'coupled':bool(payload[3])}
        report['both_earbuds_report_AZD2']=report['post_reboot_versions']==['R640XXU0AZD2']*2
        report['post_probe_directory']=str(a.post_probe.resolve())
        summary_path=a.post_probe/'summary.json'
        if summary_path.exists():
            post_summary=json.loads(summary_path.read_text(encoding='utf-8-sig'))
            report['post_fota_results']=post_summary.get('fota_results',[])
    if a.trace:
        trace=a.trace.read_bytes()
        matches=re.findall(rb'LABPROBE: HW 165 SW:[0-9A-Fa-f]+',trace)
        report['runtime_probe_observed']=bool(matches)
        report['runtime_probe_lines']=[x.decode() for x in matches]
        report['trace_sha256']=hashlib.sha256(trace).hexdigest()
        report['trace_path']=str(a.trace.resolve())
    if a.name_read:
        name_read=json.loads(a.name_read.read_text(encoding='utf-8-sig'))
        report['live_name_read']=name_read
        report['firmware_name_probe_observed']=(name_read.get('read_status')=='Success' and
            name_read.get('live_gatt_name')==manifest.get('expected_name') and manifest.get('expected_name') is not None)
    (a.output or a.run/'independent-verification.json').write_text(json.dumps(report,indent=2)+'\n',encoding='utf-8')
    print(json.dumps({k:v for k,v in report.items() if k!='device_results'},indent=2))


if __name__=='__main__':
    main()
