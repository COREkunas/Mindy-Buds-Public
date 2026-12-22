"""Offline codec screening. Inputs are existing recordings/public references only.

STOI is an intelligibility proxy, not a listening verdict or deployment proof.
External codecs run on the PC. Compact differential codecs below are prototypes
until a separately built ARM candidate and independent decoder agree.
"""
import hashlib
import json
import math
import subprocess
import sys
import wave
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT/'tools/audio-metrics'))
import numpy as np
from scipy import signal
from pystoi import stoi

OUT = ROOT/'call-audio/overnight-20261112'
STEPS = [7,8,9,10,11,12,13,14,16,17,19,21,23,25,28,31,34,37,41,45,50,55,60,66,73,80,88,97,107,118,130,143,157,173,190,209,230,253,279,307,337,371,408,449,494,544,598,658,724,796,876,963,1060,1166,1282,1411,1552,1707,1878,2066,2272,2499,2749,3024,3327,3660,4026,4428,4871,5358,5894,6484,7132,7845,8630,9493,10442,11487,12635,13899,15289,16818,18500,20350,22385,24623,27086,29794,32767]
TABLES = {2: [-1,2], 3: [-1,-1,1,2], 4: [-1,-1,-1,-1,2,4,6,8]}


def run(args):
    result = subprocess.run(args, capture_output=True, text=True, encoding='utf-8', errors='replace')
    if result.returncode:
        raise RuntimeError(' '.join(map(str,args))+'\n'+result.stderr[-2500:])
    return result.stdout


def ffmpeg(args):
    return run(['ffmpeg','-hide_banner','-loglevel','error','-y',*map(str,args)])


def read(path):
    with wave.open(str(path),'rb') as w:
        assert w.getsampwidth()==2 and w.getnchannels()==1
        return np.frombuffer(w.readframes(w.getnframes()),dtype='<i2').astype(np.float64),w.getframerate()


def write(path, data, rate):
    with wave.open(str(path),'wb') as w:
        w.setnchannels(1);w.setsampwidth(2);w.setframerate(rate)
        w.writeframes(np.clip(np.round(data),-32768,32767).astype('<i2').tobytes())


def differential(samples,bits,block=1024,fast=False):
    """Independent block first sample + step index; greedy differential quantizer.

    Generalized IMA WAV update table by default; optional 3-bit SWF-style
    adaptation is explicitly a different prototype, not a WAV/RTP claim.
    """
    table=[-1,-1,2,4] if fast else TABLES[bits]
    index=0; decoded=[]; payload=0; blocks=0
    for at in range(0,len(samples),block):
        chunk=samples[at:at+block];pred=int(chunk[0]);decoded.append(pred)
        payload+=4+((len(chunk)-1)*bits+7)//8;blocks+=1
        for sample in chunk[1:]:
            diff=int(sample)-pred;sign=diff<0;diff=abs(diff)
            step=STEPS[index];delta=step>>(bits-1);code=0;bit=1<<(bits-2)
            while bit:
                if diff>=step:code|=bit;diff-=step;delta+=step
                step>>=1;bit>>=1
            pred=max(-32768,min(32767,pred+(-delta if sign else delta)))
            index=max(0,min(88,index+table[code]));decoded.append(pred)
    return np.array(decoded,dtype=np.float64),payload,blocks


def resample(data,rate,target):
    g=math.gcd(rate,target)
    return signal.resample_poly(data,target//g,rate//g)


def metrics(reference,decoded):
    # Integer-sample delay alignment only: no frequency shaping or gain fitting.
    n=min(len(reference),len(decoded));x=reference[:n];y=decoded[:n]
    corr=signal.correlate(y,x,mode='full',method='fft')
    lags=signal.correlation_lags(len(y),len(x));mask=np.abs(lags)<=3200
    lag=int(lags[mask][np.argmax(corr[mask])])
    if lag>0:x=x[:-lag];y=y[lag:]
    elif lag<0:x=x[-lag:];y=y[:lag]
    n=min(len(x),len(y));x=x[:n];y=y[:n]
    energy=float(np.dot(x,x));err=float(np.dot(x-y,x-y))
    snr=10*math.log10((energy+1e-9)/(err+1e-9))
    seg=[]
    for k in range(0,n-320,320):
        a=x[k:k+320];b=y[k:k+320];e=float(np.dot(a,a))
        if e/320 > (32768*10**(-45/20))**2:
            seg.append(max(-10,min(35,10*math.log10((e+1e-9)/(float(np.dot(a-b,a-b))+1e-9)))))
    return dict(stoi=float(stoi(x,y,16000,extended=False)),estoi=float(stoi(x,y,16000,extended=True)),
                snr_db=snr,segmental_snr_db=float(np.mean(seg)) if seg else None,delay_samples16k=lag,
                compared_seconds=n/16000,output_peak=float(max(abs(y))),clipped_fraction=float(np.mean(abs(y)>=32767)))


def main():
    reference=OUT/'reference';reference.mkdir(exist_ok=True)
    sources=[('user-clean',ROOT/'audio-state-probe/wasapi-test-20261110-121930-340/buds-listen-plus12dB.wav','Original earlier user speech; no new recording'),
             ('xiph-speech',reference/'xiph-speech-original.wav','Xiph public uncompressed speech example, https://opus-codec.org/examples/'),
             ('call-local',ROOT/'call-audio/r011/first-call-pc-wav/local.wav','Real R011 local channel; already lossy IMA4 8 kHz, tandem-coding test only'),
             ('call-remote',ROOT/'call-audio/r011/first-call-pc-wav/remote.wav','Real R011 remote channel; already lossy IMA4 8 kHz, tandem-coding test only')]
    variants=[]
    for bits,fast in [(4,False),(3,False),(3,True),(2,False)]:
        for block in ([1024,2048] if bits==3 else [1024]):
            variants.append(dict(name=f'ima{bits}'+('-fast' if fast else '')+f'-8k-b{block}',kind='compact',rate=8000,bits=bits,block=block,fast=fast))
    for rate in (6000,4000):
        variants.append(dict(name=f'ima4-{rate//1000}k-b1024',kind='compact',rate=rate,bits=4,block=1024,fast=False))
    for bits in (2,3,4):variants.append(dict(name=f'g726-{bits*8}k',kind='g726',rate=8000,bits=bits,bitrate=bits*8000))
    for bitrate in (8000,12000,16000):variants.append(dict(name=f'opus-{bitrate//1000}k',kind='opus',rate=16000,bitrate=bitrate))
    for bitrate in (16000,24000,32000):variants.append(dict(name=f'lc3-{bitrate//1000}k',kind='lc3',rate=16000,bitrate=bitrate))
    for bitrate in (8000,12000):variants.append(dict(name=f'speex-{bitrate//1000}k',kind='speex',rate=8000,bitrate=bitrate))
    variants.append(dict(name='codec2-3200',kind='codec2',rate=8000,bitrate=3200))
    report=dict(scope='OFFLINE PC codec survey; no firmware deployment or hardware CPU claims',
                objective_metric_limit='STOI/eSTOI are proxies, not percent words understood. SNR penalizes bandwidth loss and is not a perceptual ranking. All delay corrections are listed. Final listening required.',
                dependencies={'numpy':np.__version__,'scipy':__import__('scipy').__version__,'pystoi':__import__('importlib.metadata').metadata.version('pystoi')},
                ffmpeg_version=run(['ffmpeg','-version']).splitlines()[0],variants=variants,sources=[],results=[],errors=[])
    for name,source,note in sources:
        assert source.is_file(),source
        normalized=reference/(name+'-16k.wav')
        ffmpeg(['-i',source,'-ac','1','-ar','16000','-c:a','pcm_s16le',normalized])
        x,rate=read(normalized);duration=len(x)/rate
        report['sources'].append(dict(name=name,path=str(source),sha256=hashlib.sha256(source.read_bytes()).hexdigest(),duration_seconds=duration,note=note))
        folder=OUT/'quality'/name;folder.mkdir(parents=True,exist_ok=True)
        for v in variants:
            try:
                output=folder/(v['name']+'.wav');encoder_input=folder/(v['name']+'-input.wav')
                ffmpeg(['-i',normalized,'-ar',str(v['rate']),'-c:a','pcm_s16le',encoder_input])
                narrow,_=read(encoder_input)
                if v['kind']=='compact':
                    y,payload,blocks=differential(narrow,v['bits'],v['block'],v['fast'])
                    write(output,y,v['rate'])
                    two_rate=2*(payload+48*blocks+48)/duration
                    bitrate=8*payload/duration
                    overhead='Exact BCA48 headers + per-block state + END, two symmetric copies of this duration'
                else:
                    if v['kind']=='g726':
                        encoded=folder/(v['name']+'.g726le')
                        ffmpeg(['-i',encoder_input,'-c:a','g726le','-b:a',str(v['bitrate']),'-f','g726le',encoded])
                        ffmpeg(['-f','g726le','-code_size',str(v['bits']),'-sample_rate','8000','-i',encoded,'-c:a','pcm_s16le',output])
                    else:
                        extension={'opus':'.opus','lc3':'.lc3','speex':'.spx','codec2':'.c2'}[v['kind']]
                        encoded=folder/(v['name']+extension)
                        extra={'opus':['-c:a','libopus','-b:a',str(v['bitrate']),'-application','voip','-vbr','off','-compression_level','0','-frame_duration','20'],
                               'lc3':['-c:a','liblc3','-b:a',str(v['bitrate']),'-frame_duration','10'],
                               'speex':['-c:a','libspeex','-b:a',str(v['bitrate']),'-vbr','0','-compression_level','3'],
                               'codec2':['-c:a','libcodec2','-mode','3200']}[v['kind']]
                        ffmpeg(['-i',encoder_input,*extra,encoded])
                        ffmpeg(['-i',encoded,'-ar',str(v['rate']),'-c:a','pcm_s16le',output])
                    y,_=read(output)
                    bitrate=v['bitrate'];two_rate=2*(bitrate/8+52/.12)
                    overhead='Design estimate: two CBR directions, 52-byte envelope every 120 ms. Codec state/framing recovery not implemented; container size excluded.'
                y16=resample(y,v['rate'],16000)
                row=dict(source=name,variant=v['name'],nominal_codec_bits_per_second_per_direction=bitrate,
                         estimated_two_direction_BCA_bytes_per_second=two_rate,margin_against_8520_Bps=1-two_rate/8520,
                         accounting=overhead,preview=str(output),**metrics(x,y16))
                report['results'].append(row)
                print(name,v['name'],'eSTOI',round(row['estoi'],4),'SNR',round(row['snr_db'],2),'B/s',round(two_rate,1),flush=True)
            except Exception as e:
                report['errors'].append(dict(source=name,variant=v['name'],error=str(e)))
                print('ERROR',name,v['name'],str(e)[:300],flush=True)
            (OUT/'quality-survey.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print('Completed',len(report['results']),'variants; errors',len(report['errors']),flush=True)


if __name__=='__main__':main()
