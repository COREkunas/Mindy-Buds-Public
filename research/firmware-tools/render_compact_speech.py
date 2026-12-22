"""Speech previews from the exact candidate ARM binaries, not a desktop encoder.

Uses existing clean speech plus tandem-coded real call references. UART/radio,
timers and microphone/DSP are modeled. No device is contacted or recorded.
"""
import hashlib
import json
import sys
from pathlib import Path
from survey_voice_codecs import OUT, read, write, metrics, resample, np
from test_call_audio_compact import simulate, PROFILES
from test_call_audio_r011 import Machine as R011Machine, append as append11, packets as packets11, filtered_reference


def baseline(values, seconds):
    m=R011Machine();assert m.start(seconds=seconds)[2]==0
    stream=bytearray();ack=0;next_poll=0
    for at in range(0,16000*seconds,120):
        m.tick=(0xffff0000+at)&0xffffffff
        for d in (0,1):m.capture(d,values[d][at:at+120])
        if at>=next_poll:
            ack=append11(m.batch(ack),stream,ack);next_poll=at+3200
    m.advance(20)
    for _ in range(100):
        b=m.batch(ack);ack=append11(b,stream,ack)
        if b[-1][14]&2:break
    final=m.batch(ack);assert final[0][14]==7 and len(final[0])==16
    return bytes(stream),packets11(stream)


def main():
    folder=OUT/'arm-speech';folder.mkdir(exist_ok=True)
    sources=['user-clean','xiph-speech','call-local','call-remote']
    report=dict(scope='Actual ARM codec + PCM hooks; simulated input/radio; no hardware access',
                method='First five seconds for streaming. For two-second RAM previews, choose the highest-energy two-second interval within those five seconds, separately per source, to avoid mostly silent clips. No gain fitting. Exact 63-tap Q15 FIR. STOI/eSTOI are proxies, not word-accuracy percentages.',results=[],sources=[])
    for pair in (sources[:2],sources[2:]):
        inputs=[]
        for name in pair:
            path=OUT/'reference'/f'{name}-16k.wav';samples,rate=read(path);assert rate==16000
            inputs.append([int(x) for x in samples[:80000]])
            report['sources'].append(dict(name=name,path=str(path),sha256=hashlib.sha256(path.read_bytes()).hexdigest(),tandem=name.startswith('call-')))
        assert all(len(x)==80000 for x in inputs)
        for profile in ('R011','R012','R013','R014','R015'):
            seconds=2 if profile=='R014' else 5
            offsets=[max(range(0,48001,8000),key=lambda i:sum(v*v for v in x[i:i+32000])) if seconds==2 else 0 for x in inputs]
            values=[x[off:off+16000*seconds] for x,off in zip(inputs,offsets)]
            if profile=='R011':data,rows=baseline(values,seconds)
            else:_,data,rows,_=simulate(profile,values=values)
            path=folder/(profile+'-'+pair[0]+'-'+pair[1]+'.bca');path.write_bytes(data)
            for d,name in enumerate(pair):
                channel=[r for r in rows if r['direction']==d]
                assert channel[-1]['kind']==2 and channel[-1]['lost']==0 and all(r['flags']==0 for r in channel)
                pcm=[x for r in channel for x in r['samples']];assert len(pcm)==seconds*8000
                preview=folder/f'{profile}-{name}.wav';write(preview,pcm,8000)
                reference=np.asarray(values[d],dtype=float);narrow=np.asarray(filtered_reference(values[d]),dtype=float)
                pcm=np.asarray(pcm,dtype=float)
                write(folder/f'reference-{seconds}s-{name}.wav',reference,16000)
                write(folder/f'fir-reference-{seconds}s-{name}.wav',narrow,8000)
                row=dict(profile=profile,source=name,seconds=seconds,source_start_seconds=offsets[d]/16000,tandem=name.startswith('call-'),
                    preview=str(preview),bca_path=str(path),two_way_BCA_bytes=len(data),two_way_BCA_Bps=len(data)/seconds,
                    against_input=metrics(reference,resample(pcm,8000,16000)),
                    codec_only_against_exact_FIR=metrics(resample(narrow,8000,16000),resample(pcm,8000,16000)))
                report['results'].append(row)
                print(profile,name,'eSTOI',round(row['against_input']['estoi'],4),'B/s',round(len(data)/seconds,1),flush=True)
        (OUT/'arm-speech-quality.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')


if __name__=='__main__':main()
