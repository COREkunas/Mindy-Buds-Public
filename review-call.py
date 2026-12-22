"""Verify an exported Mindy Buds session locally without reading any other call."""
import argparse, binascii, hashlib, json, struct, wave
from pathlib import Path

def check(ok, message):
    if not ok:
        raise ValueError(message)

def inspect(folder):
    info=json.loads((folder/'result.json').read_text(encoding='utf-8'))
    check(info['profile'] in ('R016','R017','R018') and not info['caps_only'],'Not a call session')
    root=folder/'wav'
    meta=json.loads((root/'capture.json').read_text(encoding='utf-8'))
    master=root/('call-partial.wav' if meta['partial'] else 'call.wav')
    with master.open('rb') as f:
        check(hashlib.file_digest(f,'sha256').hexdigest()==meta['wavSha256'],'WAV hash')
    with wave.open(str(master)) as w:
        check((w.getnchannels(),w.getframerate(),w.getnframes())==(2,16000,meta['frames']),'WAV format')
    result=dict(profile=info['profile'],seconds=meta['frames']/16000,phase=info['phase'],
                route_ms=info.get('route_ms'),polls=info.get('polls'),max_batch_ms=info.get('max_batch_ms'),
                slow_batches=info.get('slow_batches_start_ms_duration_ms_bytes'),channels={})
    if info.get('app_revision')=='R020':
        result['timing']={k:info.get(k) for k in ('manual','prepared_link','connect_attempts',
            'request_to_start_ack_ms','drain_ms','stop_reason','check_edges')}
        result['timing']['start_ack_before_route_ms']=info['route_elapsed_ms']-info['armed_elapsed_ms']
    counters=[0,0]
    holes=[[],[]]
    ended=[False,False]
    with (folder/'capture.bca').open('rb') as f:
        while h:=f.read(48):
            check(len(h)==48 and h[:5]==b'BCA1\x01' and h[7]==6,'Bad codec/header')
            d=h[6]
            check(d<2 and not ended[d] and h[5] in (1,2),'Bad packet order')
            session,seq,start,rate,n,size,dropped,clock,error,crc,hcrc=struct.unpack_from('<IIIIHHIIIII',h,8)
            check(rate==8000 and session==meta['session'] and not error,'Rate, session or device error')
            body=f.read(size)
            check(binascii.crc32(h[:44])==hcrc and len(body)==size and binascii.crc32(body)==crc,'Bad CRC')
            check(start>=counters[d],'Overlapping samples')
            if start>counters[d]:
                offset=meta['channels'][d]['alignmentOffset16kSamples']/16000
                holes[d].append(dict(start_s=counters[d]/8000+offset,duration_ms=(start-counters[d])/8))
            counters[d]=start+n
            ended[d]=h[5]==2
    check(all(ended),'Missing END packet')
    for d,c in enumerate(meta['channels']):
        check(counters[d]==c['totalSamples'],'Sample count differs')
        missing=sum(x['duration_ms'] for x in holes[d])
        check(missing*8==c['silenceForMissingSamples'],'Sample gaps differ')
        result['channels'][c['direction']]=dict(gaps=holes[d],missing_ms=missing,
            received_s=c['receivedSamples']/8000,device_loss_ms=c['deviceDroppedSamples']/8,
            transport_loss_ms=c['transportMissingSamples']/8)
    result['no_internal_gaps']=not any(holes)
    if result['route_ms']:
        result['route_minus_wav_ms']=round(result['route_ms']-result['seconds']*1000,3)
    return result

if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('folder',type=Path)
    args=parser.parse_args()
    print(json.dumps(inspect(args.folder),indent=2))
