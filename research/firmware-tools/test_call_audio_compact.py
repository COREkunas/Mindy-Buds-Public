"""Execute compact candidate ARM code with stock allocator/RX/send-size gate.

Radio, timer, scheduling, mutex and TX processing remain modeled. No hardware
access occurs. Candidate build is separate so verification cannot rebuild R011.
"""
import argparse
import binascii
import hashlib
import json
import math
import random
import struct
import subprocess
import sys
import unittest
import wave
from pathlib import Path
from build_call_audio_compact import PROFILES, ROOT
from test_call_audio_r008 import Machine as Base
from test_call_audio_r009 import NativeSizeGate
from unicorn import UC_HOOK_CODE, UC_PROT_READ, UC_PROT_EXEC
from unicorn.arm_const import *
from verify_r011_saved_capture import STEPS

PROFILE='R012'


def decode_block(payload,count,bits,predict_quarters=0):
    require=lambda b: (_ for _ in ()).throw(AssertionError('Invalid compact block')) if not b else None
    require(len(payload)==4+((count-1)*bits+7)//8 and 1<=count<=2048)
    pred,index,res=struct.unpack_from('<hBB',payload);require(index<=88 and res==0)
    unused=(8-(count-1)*bits%8)%8
    if unused:require(payload[-1]>>(8-unused)==0)
    codes=int.from_bytes(payload[4:],'little');mask=(1<<(bits-1))-1
    table=[-1,-1,2,4] if bits==3 else [-1,2];out=[pred];previous=pred
    for k in range(count-1):
        code=(codes>>(bits*k))&((1<<bits)-1);magnitude=code&mask;step=STEPS[index]
        # Decoder expressed independently of encoder's greedy threshold loop.
        delta=step>>(bits-1)
        for b in range(bits-1):delta+=(step>>(bits-2-b))*((magnitude>>b)&1)
        forecast=max(-32768,min(32767,pred+((pred-previous)*predict_quarters>>2)))
        previous=pred;pred=max(-32768,min(32767,forecast+(-delta if code&(1<<(bits-1)) else delta)))
        index=max(0,min(88,index+table[magnitude]));out.append(pred)
    return out


def packets(data,profile):
    config=PROFILES[profile];rows=[];at=0
    while at<len(data):
        h=data[at:at+48];assert len(h)==48 and h[:5]==b'BCA1\1' and h[7]==config['codec']
        count,n=struct.unpack_from('<HH',h,24);p=data[at+48:at+48+n]
        assert len(p)==n and binascii.crc32(h[:44])==struct.unpack_from('<I',h,44)[0] and binascii.crc32(p)==struct.unpack_from('<I',h,40)[0]
        row=dict(kind=h[5],direction=h[6],session=struct.unpack_from('<I',h,8)[0],sequence=struct.unpack_from('<I',h,12)[0],index=struct.unpack_from('<I',h,16)[0],rate=struct.unpack_from('<I',h,20)[0],count=count,lost=struct.unpack_from('<I',h,28)[0],tick=struct.unpack_from('<I',h,32)[0],flags=struct.unpack_from('<I',h,36)[0],encoded=p)
        assert row['rate'] in (0,8000) and row['kind'] in (1,2) and row['direction']<2
        row['samples']=decode_block(p,count,config['bits'],config.get('predict_quarters',0)) if h[5]==1 else []
        if h[5]==2:assert count==n==0
        rows.append(row);at+=48+n
    assert at==len(data);return rows


class Machine(Base):
    def __init__(self,profile=PROFILE,heap_size=0x7800):
        self.profile=profile;self.config=PROFILES[profile];self.gate=NativeSizeGate()
        self.attempts=[];self.fail_data_at=None;self.data_calls=0;self.port=3
        self.instructions=0;self.critical=0;self.max_critical=0
        super().__init__(heap_size,out=ROOT/'call-audio'/profile.lower())
        self.u.hook_del(self.code_hook)
        for a in [0x1033e3d8,0x1033dce8,0x10055718,0x1031f370,0x1031f3dc,0x1018de50,0x1021a844,0x10216924,0x1008db8c,0x10055dd0]:
            self.u.hook_add(UC_HOOK_CODE,self.hook,begin=a,end=a)
        self.u.mem_protect(0x10020000,0x8a0000,UC_PROT_READ|UC_PROT_EXEC)
    def hook(self,u,at,size,unused):
        if at!=0x1021a844:return super().hook(u,at,size,unused)
        ptr=u.reg_read(UC_ARM_REG_R0);p=u.reg_read(UC_ARM_REG_R1);n=u.reg_read(UC_ARM_REG_R2)
        msg=bytes(u.mem_read(ptr,25));assert msg[:2]==b'\x44\0' and msg[12]==255
        payload=bytes(u.mem_read(p,n));self.attempts.append(payload);result=self.gate.check(n)
        if n>40:
            self.data_calls+=1
            if self.data_calls==self.fail_data_at:result=-520
        if not result:self.responses.append(payload)
        u.reg_write(UC_ARM_REG_R0,result&0xffffffff);u.reg_write(UC_ARM_REG_PC,u.reg_read(UC_ARM_REG_LR))
    def start(self,session=123,seconds=5):
        if self.profile=='R018' and not self.get(0x20052808):
            r=self.request(0x7f34,b'P')
            if r[2]:return r
        return super().start(session,seconds)
    def request(self,prop,extra=b'',peer=b'ABCDEF'):
        p=struct.pack('<H',prop)+extra;self.u.mem_write(0x201f0000,p)
        msg=bytearray(28);struct.pack_into('<H2xIH',msg,0,0x44,0x201f0000,len(p));msg[10]=self.port;msg[14:20]=peer;self.u.mem_write(0x201f1000,bytes(msg))
        old=len(self.responses);self.call('bca_read_hook',0x201f1000)
        return self.responses[-1] if len(self.responses)>old else None
    def batch(self,ack,stop=False):
        at=len(self.responses);self.poll(ack,stop);return self.responses[at:]
    def profile_instruction(self,u,at,size,unused):
        self.instructions+=1
        if u.reg_read(UC_ARM_REG_PRIMASK):self.critical+=1;self.max_critical=max(self.max_critical,self.critical)
        else:self.critical=0


def append(batch,stream,ack,window=8):
    assert 1<=len(batch)<=window
    for i,r in enumerate(batch):
        assert r[2:4]==b'\0\2' and len(r)<=496 and struct.unpack_from('<H',r,12)[0]==len(r)-16
        serial=struct.unpack_from('<I',r,8)[0]
        assert bool(r[14]&4)==(i==len(batch)-1)
        if len(r)>16:assert serial==ack+1;stream.extend(r[16:]);ack=serial
        else:assert serial==ack
    return ack


def simulate(profile,intervals=(400,),rate=16000,seconds=None,values=None):
    config=PROFILES[profile];seconds=seconds or config['seconds'];m=Machine(profile)
    m.word(0x200554a0,rate);m.word(0x200554b4,rate);assert m.start(seconds=seconds)[2]==0
    data=bytearray();ack=0;next_poll=0;k=0;source=[[],[]];chunk=rate*75//10000
    for at in range(0,rate*seconds,chunk):
        m.tick=(0xffff0000+at*16000//rate)&0xffffffff
        for d,f in ((0,440),(1,880)):
            v=values[d][at:at+chunk] if values else [int(10000*math.sin(2*math.pi*f*(at+i)/rate)) for i in range(min(chunk,rate*seconds-at))]
            source[d].extend(v);m.capture(d,v)
        if not config['store'] and at*1000/rate>=next_poll:
            ack=append(m.batch(ack),data,ack,config['window']);next_poll=at*1000/rate+intervals[k%len(intervals)];k+=1
    m.advance(5000 if config['store'] else 20)
    for _ in range(100):
        batch=m.batch(ack);ack=append(batch,data,ack,config['window'])
        if batch[-1][14]&2:break
    else:raise AssertionError('Drain incomplete')
    final=m.batch(ack);assert len(final)==1 and final[0][14]==7 and len(final[0])==16
    return m,bytes(data),packets(data,profile),source


def oracle_swf(row,bits,target,predict_quarters=0):
    """Wrap actual ARM codes into an FLV/SWF decoder fixture for FFmpeg.
    The SWF container has a six-bit initial index, so only representable block
    starts are used. Encoded samples can still visit all 89 adaptation states.
    """
    p=row['encoded'];predictor,index,res=struct.unpack_from('<hBB',p);assert index<64 and res==0
    parts=[]
    def put(n,size):parts.extend((n>>k)&1 for k in range(size-1,-1,-1))
    put(bits-2,2);put(predictor&65535,16);put(index,6)
    codes=int.from_bytes(p[4:],'little')
    for k in range(row['count']-1):put((codes>>(bits*k))&((1<<bits)-1),bits)
    parts.extend([0]*((-len(parts))%8))
    raw=bytes(sum(parts[i+j]<<(7-j) for j in range(8)) for i in range(0,len(parts),8))
    body=b'\x16'+raw
    tag=b'\x08'+len(body).to_bytes(3,'big')+bytes(7)+body
    flv=b'FLV\1\4'+(9).to_bytes(4,'big')+bytes(4)+tag+len(tag).to_bytes(4,'big')
    path=target.with_suffix('.flv');path.write_bytes(flv)
    subprocess.run(['ffmpeg','-hide_banner','-loglevel','error','-y','-i',str(path),'-f','s16le','-acodec','pcm_s16le',str(target)],check=True)
    decoded=struct.unpack('<'+'h'*(target.stat().st_size//2),target.read_bytes())
    actual=list(decoded[:row['count']])
    if predict_quarters:
        # FFmpeg independently reconstructs the quantizer deltas and step
        # adaptation. This bounded sine fixture must never clip its accumulator.
        assert max(abs(x) for x in actual)<32767
        prior=pred=actual[0];reconstructed=[pred]
        for i in range(1,len(actual)):
            predicted=max(-32768,min(32767,pred+((pred-prior)*predict_quarters>>2)))
            prior=pred;pred=max(-32768,min(32767,predicted+actual[i]-actual[i-1]));reconstructed.append(pred)
        actual=reconstructed
    assert actual==row['samples']
    return len(decoded)


class Tests(unittest.TestCase):
    def test_explicit_reservation(self):
        if PROFILE!='R018':self.skipTest('R018 only')
        m=Machine(PROFILE)
        start=lambda:Base.start(m,seconds=255)
        self.assertEqual(start()[2],3)
        self.assertEqual(m.request(0x7f34,b'X')[2],1)
        self.assertEqual(m.alloc_calls,0)
        h=m.get(0x200cad38)+8
        free=m.get(h)
        m.word(h,24811)
        self.assertEqual(m.request(0x7f34,b'P')[2],3)
        self.assertEqual(m.alloc_calls,0)
        m.word(h,free)
        for _ in range(2):self.assertEqual(m.request(0x7f34,b'P')[2],0)
        self.assertEqual(m.alloc_calls,1)
        state=m.get(0x20052808)+60
        self.assertEqual(m.get(state+16),0)
        m.capture(0,[1000]*120)
        self.assertEqual(m.get(state+24),0)
        m.advance(299000)
        m.word(h,13000)
        self.assertEqual(start()[2],0)
        self.assertEqual(m.alloc_calls,1)
        self.assertEqual(m.request(0x7f34,b'P')[2],2)
        self.assertEqual(m.get(state+16),1)
    def test_caps_size_heap_and_forwarding(self):
        m=Machine(PROFILE);c=PROFILES[PROFILE];r=m.request(0x7f30)
        self.assertEqual(struct.unpack('<6I',r[16:]),(int.from_bytes(PROFILE.encode(),'little'),0xffff0000//16,m.get(m.get(0x200cad38)+8),c['context'],c['seconds'],12288))
        self.assertEqual(m.call('bca_state_bytes'),c['state']);self.assertEqual(m.call('bca_context_bytes'),c['context'])
        m.request(0x200);self.assertEqual(m.forwarded,1);self.assertEqual(m.request(0x7f34)[2],1)
        self.assertEqual(m.alloc_calls,0);self.assertEqual(m.start(seconds=c['seconds'])[2],0);self.assertEqual(m.alloc_calls,1)
        self.assertGreaterEqual(m.get(m.get(0x200cad38)+8),12288)
        lo=Machine(PROFILE,0x4000);self.assertEqual(lo.start(seconds=c['seconds'])[2],3);self.assertEqual(lo.alloc_calls,0)
    def test_probe_and_native_failure(self):
        m=Machine(PROFILE);at=len(m.responses);m.request(0x7f35);r=m.responses[at:]
        self.assertEqual(len(r),m.config['window']);self.assertTrue(all(len(x)==496 and x[16:]==b'\x5a'+bytes(478)+b'\xa5' for x in r))
        self.assertEqual(m.alloc_calls,0)
        m=Machine(PROFILE);m.fail_data_at=2;m.request(0x7f35)
        self.assertEqual(m.responses[-1][2],6);self.assertEqual(struct.unpack_from('<i',m.responses[-1],16)[0],-520)
    def test_full_real_hooks_without_loss(self):
        c=PROFILES[PROFILE];m,data,rows,_=simulate(PROFILE,(c['probe_ms'],))
        for d in (0,1):
            channel=[r for r in rows if r['direction']==d]
            self.assertEqual(sum(r['count'] for r in channel),8000*c['seconds'])
            self.assertEqual(channel[-1]['lost'],0);self.assertEqual(channel[-1]['kind'],2)
            self.assertEqual([r['sequence'] for r in channel],list(range(len(channel))))
        self.assertTrue(all(r['flags']==0 for r in rows))
        folder=ROOT/'call-audio'/PROFILE.lower();(folder/'synthetic-native-path.bca').write_bytes(data)
        for d in (0,1):
            pcm=sum((r['samples'] for r in rows if r['direction']==d),[])
            with wave.open(str(folder/f'synthetic-{d}.wav'),'wb') as w:
                w.setnchannels(1);w.setsampwidth(2);w.setframerate(8000);w.writeframes(struct.pack('<'+'h'*len(pcm),*pcm))
    def test_independent_ffmpeg_decoder(self):
        _,_,rows,_=simulate(PROFILE)
        row=next(r for r in rows if r['kind']==1)
        decoded=oracle_swf(row,PROFILES[PROFILE]['bits'],ROOT/'call-audio'/PROFILE.lower()/'ffmpeg-oracle.pcm',PROFILES[PROFILE].get('predict_quarters',0))
        self.assertGreaterEqual(decoded,row['count'])
    def test_eight_khz_input(self):
        _,_,rows,_=simulate(PROFILE,rate=8000)
        self.assertEqual(sum(r['count'] for r in rows),16000*PROFILES[PROFILE]['seconds'])
        self.assertTrue(all(r['lost']==0 for r in rows))
    def test_retry_is_identical_and_ack_required(self):
        m=Machine(PROFILE);m.start(seconds=m.config['seconds'])
        for _ in range(6):
            for d in (0,1):m.capture(d,[1000]*1440)
        m.fail_data_at=2;at=len(m.attempts);m.batch(0,True)
        attempted=m.attempts[at:];self.assertEqual(attempted[-1][2],6)
        retry=m.batch(0,True);self.assertEqual(retry[:2],attempted[:2])
        self.assertEqual(m.batch(0,True),retry);self.assertEqual(m.poll(999)[2],5)
    def test_bad_parameters_owner_and_unhandled_pcm(self):
        m=Machine(PROFILE);self.assertEqual(m.start(seconds=m.config['seconds']+1)[2],1)
        self.assertEqual(m.start(seconds=m.config['seconds'])[2],0)
        self.assertEqual(m.poll(0,peer=b'OTHER!')[2],4)
        m.word(0x200554b4,48000);m.capture(1,[1,-2,32767,-32768])
        self.assertEqual(struct.unpack('<4i',m.u.mem_read(0x201d2000,16)),(256,-512,32767*256,-32768*256))
        rows=packets(b''.join(r[16:] for r in m.batch(0)),PROFILE)
        self.assertTrue(any(r['direction']==1 and r['flags']==8 for r in rows))
    def test_no_poll_and_store_reconnect_policy(self):
        m=Machine(PROFILE);m.start(seconds=m.config['seconds']);m.capture(0,[10]*120);m.advance(1100);m.capture(1,[20]*120)
        context=m.get(0x20052808)
        # Context prefix = 10 uint32, lengths, owner/busy; see platform struct.
        audio=context+48+2*m.config['window']
        self.assertEqual(m.get(audio+16),1 if m.config['store'] else 0)
        m.port=4
        if m.config['store']:
            self.assertEqual(m.poll(0)[2],0)
            m.advance(10000);self.assertEqual(m.start(456,seconds=2)[2],2)
        else:self.assertEqual(m.poll(0)[2],4)
    def test_masked_work_is_bounded_and_large_callback_does_not_allocate(self):
        m=Machine(PROFILE);m.start(seconds=m.config['seconds']);allocations=m.alloc_calls
        hook=m.u.hook_add(UC_HOOK_CODE,m.profile_instruction)
        for _ in range(4):
            for d in (0,1):m.capture(d,[32767,-32768]*720)
        m.batch(0,True);m.u.hook_del(hook)
        self.assertEqual(m.alloc_calls,allocations);self.assertLess(m.max_critical,6500)
        (ROOT/'call-audio'/PROFILE.lower()/'critical-section.json').write_text(json.dumps(dict(max_masked_instructions=m.max_critical,instructions=m.instructions,
            bound=6500,callback_input_samples=1440,poll_full_packets_included=True,warning='Instruction counts only; Cortex/flash waitstates/interrupt latency must be measured on hardware'),indent=2)+'\n')
    def test_old_hook_cannot_continue_after_stop_or_session_change(self):
        for action in ('stop','restart'):
            m=Machine(PROFILE);m.start(seconds=m.config['seconds']);state=m.get(0x20052808)+48+2*m.config['window'];fired=[]
            def interrupt(u,at,size,unused):
                if not fired and not u.reg_read(UC_ARM_REG_PRIMASK) and m.get(state+36)==32:
                    fired.append(True)
                    if action=='stop':m.word(state+16,0)
                    else:
                        # Model a stopped-and-reinitialized state while an old
                        # audio callback is descheduled, not a second CPU.
                        u.mem_write(state,bytes(m.config['state']));u.mem_write(state,struct.pack('<5I',0x31414342,456,m.config['seconds'],0,1))
            hook=m.u.hook_add(UC_HOOK_CODE,interrupt);m.capture(0,[12000,-12000]*720);m.u.hook_del(hook)
            self.assertTrue(fired);self.assertEqual(m.get(state+36),32 if action=='stop' else 0)
            if action=='restart':m.capture(0,[1000]*120);self.assertEqual(m.get(state+36),60)
    def test_odd_callbacks_fir_and_quantizer_match_independent_reference(self):
        from test_call_audio_r011 import filtered_reference
        # High-variance input exercises every packing offset, saturation, and
        # FIR history crossing odd callback boundaries without numpy dependency.
        rng=random.Random(640);source=[rng.randint(-32768,32767) for _ in range(8192)];encoded=[]
        for chunks in ([120],[1,119,121,7,511,1440]):
            m=Machine(PROFILE);m.start(seconds=m.config['seconds']);at=k=0
            while at<len(source):
                n=min(chunks[k%len(chunks)],len(source)-at);m.tick=(0xffff0000+at)&0xffffffff
                m.capture(0,source[at:at+n])
                self.assertEqual(bytes(m.u.mem_read(0x201d2000,n*2)),struct.pack('<'+'h'*n,*source[at:at+n]));at+=n;k+=1
            stream=bytearray();ack=0
            for _ in range(10):
                b=m.batch(ack,True);ack=append(b,stream,ack,m.config['window'])
                if b[-1][14]&2:break
            rows=[r for r in packets(stream,PROFILE) if r['kind']==1 and r['direction']==0]
            self.assertEqual(sum(r['count'] for r in rows),4096)
            reference=filtered_reference(source)
            for row in rows:self.assertEqual(row['samples'][0],reference[row['index']])
            encoded.append(b''.join(r['encoded'] for r in rows))
        self.assertEqual(encoded[0],encoded[1])
        if m.config.get('predict_quarters'):
            from survey_predictive_dpcm import encode_decode
            expected=encode_decode(reference,m.config['bits'],m.config['predict_quarters'])
            self.assertEqual([x for r in rows for x in r['samples']],list(expected))
    def test_store_retention_download_retry_and_new_session_reuse(self):
        if not PROFILES[PROFILE]['store']:return
        m=Machine(PROFILE);self.assertEqual(m.start(seconds=2)[2],0);responses=len(m.responses)
        for at in range(0,32000,120):
            m.tick=(0xffff0000+at)&0xffffffff
            for d in (0,1):m.capture(d,[(-1 if d else 1)*1000]*min(120,32000-at))
        self.assertEqual(len(m.responses),responses,'Recording must not call the SMEP sender')
        m.advance(8*60*60*1000);m.port=9
        self.assertEqual(m.start(456,seconds=2)[2],2,'Unread recording cannot be overwritten')
        self.assertEqual(m.poll(0,peer=b'OTHER!')[2],4)
        m.fail_data_at=2;bad=m.batch(0);self.assertEqual(bad[-1][2],6)
        stream=bytearray();ack=0
        for _ in range(20):
            b=m.batch(ack);ack=append(b,stream,ack,m.config['window'])
            if b[-1][14]&2:break
        rows=packets(stream,PROFILE);self.assertEqual(sum(r['count'] for r in rows),32000)
        self.assertTrue(all(r['lost']==0 and r['flags']==0 for r in rows))
        self.assertEqual(m.start(456,seconds=2)[2],2,'Final data must be acknowledged')
        self.assertEqual(m.batch(ack)[0][14],7)
        self.assertEqual(m.start(456,seconds=2)[2],0);self.assertEqual(m.alloc_calls,1)
        self.assertEqual(m.poll(0)[2],4,'Previous session cannot read a new recording')


if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('profile',choices=PROFILES);args=parser.parse_args();PROFILE=args.profile
    result=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(Tests))
    output=ROOT/'call-audio'/PROFILE.lower()/'verification.json'
    manifest=json.loads((output.parent/'manifest.json').read_text())
    output.write_text(json.dumps(dict(profile=PROFILE,passed=result.wasSuccessful(),tests=result.testsRun,failures=len(result.failures),errors=len(result.errors),candidate_sha256=manifest['output_sha256'],hardware_accessed=False,stock_allocator_rx_and_send_size_gate_executed=True,radio_timer_mutex_scheduler_tx_modeled=True),indent=2)+'\n')
    sys.exit(not result.wasSuccessful())
