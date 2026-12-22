"""Audit saved R011 wire, BCA and WAV evidence. No device connection or mutation."""
import argparse
import hashlib
import json
import math
import struct
import wave
import zlib
from pathlib import Path
from verify_transfer import frames
from verify_call_audio_r011_runtime import caps, probe, require

STEPS = [7,8,9,10,11,12,13,14,16,17,19,21,23,25,28,31,34,37,41,45,50,55,60,66,73,80,88,97,107,118,130,143,157,173,190,209,230,253,279,307,337,371,408,449,494,544,598,658,724,796,876,963,1060,1166,1282,1411,1552,1707,1878,2066,2272,2499,2749,3024,3327,3660,4026,4428,4871,5358,5894,6484,7132,7845,8630,9493,10442,11487,12635,13899,15289,16818,18500,20350,22385,24623,27086,29794,32767]


def decode(data, count):
    require(0 < count <= 1024 and len(data) == 4 + count // 2, 'IMA block size')
    predictor, index, reserved = struct.unpack_from('<hBB', data)
    require(index <= 88 and reserved == 0, 'IMA state')
    if count % 2 == 0:
        require(data[-1] & 0xf0 == 0, 'Nonzero IMA padding nibble')
    pcm = [predictor]
    for k in range(count - 1):
        nibble = (data[4 + k // 2] >> (4 * (k % 2))) & 15
        step = STEPS[index]
        delta = (step >> 3) + ((step >> 2) if nibble & 1 else 0) + ((step >> 1) if nibble & 2 else 0) + (step if nibble & 4 else 0)
        predictor = max(-32768, min(32767, predictor + (-delta if nibble & 8 else delta)))
        index = max(0, min(88, index + [-1,-1,-1,-1,2,4,6,8][nibble & 7]))
        pcm.append(predictor)
    return pcm


def stamped(folder):
    streams = {d: frames(folder / f'wire.{d}.bin', 0xfc, 0xcc) for d in ('tx', 'rx')}
    events = {d: [] for d in streams}
    covered = dict.fromkeys(streams, 0)
    previous = -1
    for line in (folder / 'wire.events.jsonl').read_text().splitlines():
        e = json.loads(line)
        d = e['direction']
        require(d in covered and e['elapsed_ns'] >= previous, 'Event order')
        require(e['offset'] == covered[d] and e['bytes'] > 0, 'Event byte coverage')
        covered[d] += e['bytes']; previous = e['elapsed_ns']; events[d].append(e)
    out = {}
    for d, rows in streams.items():
        require(covered[d] == (folder / f'wire.{d}.bin').stat().st_size, 'Events must cover all saved bytes')
        end = 0; i = 0; result = []
        for mid, h, p in rows:
            end += (h & 1023) + 4
            while events[d][i]['offset'] + events[d][i]['bytes'] < end:
                i += 1
            if mid == 1 and p[:1] == b'\x44':
                require(not h & 0x2000 and len(p) >= 3, 'Capture frame envelope')
                result.append((struct.unpack_from('<H', p, 1)[0], p, events[d][i]['elapsed_ns']))
        out[d] = result
    return streams, out


def audit(folder):
    app = json.loads((folder / 'result.json').read_text())
    streams, rows = stamped(folder)
    report = dict(source_directory=str(folder.resolve()), firmware='R011', receiver='0.2.10',
                  app_result=app, tx_crc_frames=len(streams['tx']), rx_crc_frames=len(streams['rx']),
                  capture_started=False, actual_call_audio_obtained=False, receiver_running=False,
                  probes=[], caps=[], voice_content_confirmed_by_listening=False)
    session = 0; ack = 0; data = bytearray(); final = False; batches = []; start_ns = None
    accounted = 0
    for i, (prop, request, ns) in enumerate(rows['tx']):
        limit = rows['tx'][i + 1][2] if i + 1 < len(rows['tx']) else float('inf')
        replies = [(p, t) for key, p, t in rows['rx'] if ns <= t < limit and key == prop]
        accounted += len(replies)
        if prop == 0x7f30:
            require(request == b'\x44\x30\x7f' and len(replies) == 1, 'CAPS exchange')
            report['caps'].append(caps(replies[0][0]))
        elif prop == 0x7f35:
            require(request == b'\x44\x35\x7f' and len(replies) == 8, 'Probe exchange')
            for p, _ in replies: probe(p)
            ms = (replies[-1][1] - ns) / 1e6
            require(ms > 0, 'Probe timing')
            report['probes'].append(dict(elapsed_ms=ms, payload_bytes_per_second=3840000/ms))
        elif prop == 0x7f31:
            require(not session and len(request) == 9 and request[-2:] == b'\x05\xa5' and len(replies) == 1, 'START command')
            session = struct.unpack_from('<I', request, 3)[0]
            require(session != 0, 'Nonzero session')
            require(replies[0][0] == b'\x44\x31\x7f\0\2' + struct.pack('<IIHH', session, 0, 0, 0), 'START response')
            start_ns = ns
            report.update(capture_started=True, start_accepted=True, session=f'0x{session:08x}', physical_ram_allocation_verified=True)
        elif prop == 0x7f32:
            require(session and not final and len(request) == 11 and struct.unpack_from('<II', request, 3) == (session, ack), 'POLL session/ACK')
            require(1 <= len(replies) <= 8, 'POLL reply count')
            size = 0
            for k, (p, _) in enumerate(replies):
                require(len(p) >= 17 and p[3:5] == b'\0\2', 'POLL status/version')
                sid, serial, n, flags = struct.unpack_from('<IIHH', p, 5)
                require(sid == session and len(p) == 17+n and n <= 480 and flags & ~7 == 0, 'POLL envelope')
                require(bool(flags & 4) == (k == len(replies)-1), 'Batch terminator')
                require(not flags & 2 or flags & 5 == 5, 'End requires stopped batch')
                if n:
                    require(serial == ack+1, 'POLL sequence'); ack = serial
                    data.extend(p[17:]); size += n
                else:
                    require(serial == ack and len(replies) == 1, 'Empty batch serial')
            if not size and flags == 7: final = True
            batches.append(dict(bytes=size, elapsed_ms=(replies[-1][1]-ns)/1e6, final_flags=flags))
        else:
            raise ValueError(f'Unexpected command {prop:04x}')
    require(accounted == len(rows['rx']), 'Unaccounted capture replies')
    if not session:
        require(not app['wav'], 'WAV without START')
        report['status'] = 'NO_START_NO_NEW_RECORDING'
        return report
    require(final and app['phase'] == 'complete', 'Final ACK/completed app required')
    require(data == (folder / 'capture.bca').read_bytes(), 'Saved BCA differs from committed wire data')
    metadata = json.loads((folder/'wav/capture.json').read_text())
    channels = [dict(sequence=-1, cursor=0, received=0, dropped=0, gaps=0, ended=False, packets=0, pcm=[], origins=[]) for _ in range(2)]
    pos = 0; packet_count = 0
    while pos < len(data):
        h = data[pos:pos+48]
        require(len(h)==48 and h[:5]==b'BCA1\1' and h[7]==3, 'BCA header/codec')
        require(zlib.crc32(h[:44])==struct.unpack_from('<I',h,44)[0], 'BCA header CRC')
        kind, direction = h[5:7]
        require(kind in (1,2) and direction in (0,1), 'BCA kind/direction')
        sid,seq,at,rate = struct.unpack_from('<4I',h,8)
        count,n = struct.unpack_from('<HH',h,24)
        lost,tick,errors,crc = struct.unpack_from('<4I',h,28)
        payload = data[pos+48:pos+48+n]
        require(sid==session and rate==8000 and errors==0 and len(payload)==n and zlib.crc32(payload)==crc, 'BCA session/rate/errors/payload CRC')
        c=channels[direction]; gap=at-c['cursor']
        require(not c['ended'] and seq>c['sequence'] and gap>=0 and c['dropped']<=lost<=at, 'BCA ordering')
        require((seq==c['sequence']+1 and gap==0) or (seq>c['sequence']+1 and gap>0), 'BCA sequence/gap mismatch')
        c['gaps']+=gap; require(lost<=c['gaps'], 'Drop accounting')
        c['pcm'].extend([0]*gap); c['sequence']=seq; c['cursor']=at; c['dropped']=lost
        if kind==1:
            require(0<count<=1024 and at+count<=40000, 'Sample limit')
            c['pcm'].extend(decode(payload,count)); c['cursor']+=count; c['received']+=count; c['packets']+=1
            c['origins'].append(tick-at*125)
        else:
            require(count==0 and n==0 and c['received']>0, 'END contract'); c['ended']=True
        pos+=48+n; packet_count+=1
    report['channels']=[]
    for d,c in enumerate(channels):
        name=('local','remote')[d]
        require(c['ended'] and c['origins'][0]>=0, 'Channel end/initial timestamp')
        with wave.open(str(folder/f'wav/{name}.wav'),'rb') as w:
            require((w.getnchannels(),w.getframerate(),w.getsampwidth(),w.getnframes())==(1,8000,2,c['cursor']), 'Native WAV format')
            require(w.readframes(w.getnframes())==struct.pack('<'+'h'*len(c['pcm']),*c['pcm']), 'Decoded samples differ from WAV')
        m=metadata['channels'][d]
        require(m['receivedSamples']==c['received'] and m['deviceDroppedSamples']==c['dropped'] and m['transportMissingSamples']==c['gaps']-c['dropped'] and m['totalSamples']==c['cursor'], 'App/audit sample counters differ')
        report['channels'].append(dict(direction=name,received_samples=c['received'],total_samples=c['cursor'],device_dropped_samples=c['dropped'],transport_missing_samples=c['gaps']-c['dropped'],data_packets=c['packets'],rms=math.sqrt(sum(x*x for x in c['pcm'])/len(c['pcm'])),peak=max(map(abs,c['pcm'])),first_sample_clock_us=c['origins'][0],max_clock_deviation_us=max(abs(x-c['origins'][0]) for x in c['origins'])))
    wav=folder/'wav'/('call-partial.wav' if metadata['partial'] else 'call.wav')
    digest=hashlib.sha256(wav.read_bytes()).hexdigest()
    require(digest==metadata['wavSha256'], 'Stereo WAV hash')
    with wave.open(str(wav),'rb') as w:
        require((w.getnchannels(),w.getframerate(),w.getsampwidth(),w.getnframes())==(2,16000,2,metadata['frames']), 'Stereo WAV header')
    no_loss=all(c['gaps']==0 and c['cursor']==40000 for c in channels)
    require(metadata['partial']==any(c['gaps']>0 for c in channels), 'Partial flag')
    report.update(status='R011_TWO_DIRECTION_FIVE_SECOND_WAV_NO_SAMPLE_LOSS' if no_loss else 'R011_PARTIAL_WAV',actual_call_audio_obtained=True,capture_bytes=len(data),bca_packets=packet_count,captured_stream_exactly_matches_wire=True,both_end_packets_verified=True,final_ack_verified=True,mono_pcm_matches_every_received_sample=True,complete_five_seconds_both_directions=no_loss,poll_batches=batches,start_to_final_ack_ms=(rows['rx'][-1][2]-start_ns)/1e6,wav=str(wav.resolve()),wav_sha256=digest,partial=metadata['partial'],measurement_scope='Socket completion timing; five-second controlled capture only, not a guarantee for long calls.')
    return report


if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--session',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    args=parser.parse_args()
    result=audit(args.session)
    args.output.write_text(json.dumps(result,indent=2)+'\n',encoding='utf-8')
    print(json.dumps({k:v for k,v in result.items() if k!='poll_batches'},indent=2))
