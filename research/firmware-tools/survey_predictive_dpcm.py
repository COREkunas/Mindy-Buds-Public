"""Offline fixed second-order predictor screening at unchanged 2/3-bit rates.
This is an unstandardized research prototype, NOT a built/approved codec.
No filtering or gain optimization is fitted to any source. Parameter sweep is
reported in full, including regressions, for morning listening selection.
"""
import json
STEPS = [7,8,9,10,11,12,13,14,16,17,19,21,23,25,28,31,34,37,41,45,50,55,60,66,73,80,88,97,107,118,130,143,157,173,190,209,230,253,279,307,337,371,408,449,494,544,598,658,724,796,876,963,1060,1166,1282,1411,1552,1707,1878,2066,2272,2499,2749,3024,3327,3660,4026,4428,4871,5358,5894,6484,7132,7845,8630,9493,10442,11487,12635,13899,15289,16818,18500,20350,22385,24623,27086,29794,32767]

def encode_decode(samples,bits,gain_quarters):
    table=[-1,-1,2,4] if bits==3 else [-1,2];index=0;output=[]
    for at in range(0,len(samples),2048):
        chunk=samples[at:at+2048];predictor=previous=int(chunk[0]);output.append(predictor)
        for source in chunk[1:]:
            forecast=max(-32768,min(32767,predictor+((predictor-previous)*gain_quarters>>2)))
            error=int(source)-forecast;sign=error<0;error=abs(error);step=STEPS[index]
            delta=step>>(bits-1);code=0;bit=1<<(bits-2)
            while bit:
                if error>=step:code|=bit;error-=step;delta+=step
                step>>=1;bit>>=1
            previous=predictor;predictor=max(-32768,min(32767,forecast+(-delta if sign else delta)))
            index=max(0,min(88,index+table[code]));output.append(predictor)
    return output

def main():
    from survey_voice_codecs import OUT,ROOT,STEPS,read,write,resample,metrics,np
    folder=OUT/'predictive-screen';folder.mkdir(exist_ok=True)
    fir=np.asarray(json.loads((ROOT/'call-audio/r011/filter-design.json').read_text())['taps_q15'],dtype=np.int64)
    report=dict(status='PC_PROTOTYPES_ONLY_NO_FIRMWARE_CHANGE',method='Exact integer FIR then 2048-sample blocks; compare predictor = previous decoded sample + alpha times its slope; alpha fixed, not fitted. Same block header/rate as compact candidates.',
                caveat='Metrics cannot establish intelligibility alone. Two clean references plus two already-coded real-call channels; no global quality claim.',results=[])
    for name in ('user-clean','xiph-speech','call-local','call-remote'):
        x,rate=read(OUT/'reference'/f'{name}-16k.wav');assert rate==16000
        narrow=np.clip(np.convolve(x.astype(np.int64),fir)[:len(x)][1::2]>>15,-32768,32767)
        for bits in (2,3):
            for gain in range(5):
                pcm=np.array(encode_decode(narrow,bits,gain),dtype=float);preview=folder/f'{name}-{bits}bit-p{gain}of4.wav';write(preview,pcm,8000)
                row=dict(source=name,bits=bits,alpha=gain/4,preview=str(preview),tandem=name.startswith('call-'),**metrics(x,resample(pcm,8000,16000)))
                report['results'].append(row);print(name,bits,gain,'eSTOI',round(row['estoi'],4),'SNR',round(row['snr_db'],2),flush=True)
        (OUT/'predictive-screen.json').write_text(json.dumps(report,indent=2)+'\n')

if __name__=='__main__':main()
