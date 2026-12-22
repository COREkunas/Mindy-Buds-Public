"""Execute the compiled candidate with stock heap/RX/size gate.
Radio timing is a declared simulation, never a hardware throughput claim.
"""
import json,struct,unittest,sys,math,zlib,subprocess,shutil
from build_call_audio_r010 import ROOT,OUT,build
from test_call_audio_r009 import NativeSizeGate
from test_call_audio_r008 import Machine as Base
from unicorn.arm_const import *

STEPS=[7,8,9,10,11,12,13,14,16,17,19,21,23,25,28,31,34,37,41,45,50,55,60,66,73,80,88,97,107,118,130,143,157,173,190,209,230,253,279,307,337,371,408,449,494,544,598,658,724,796,876,963,1060,1166,1282,1411,1552,1707,1878,2066,2272,2499,2749,3024,3327,3660,4026,4428,4871,5358,5894,6484,7132,7845,8630,9493,10442,11487,12635,13899,15289,16818,18500,20350,22385,24623,27086,29794,32767]
def decode_block(b,count):
    pred,index,res=struct.unpack_from('<hBB',b);assert index<=88 and res==0 and len(b)==4+count//2
    samples=[pred]
    for k in range(count-1):
        n=(b[4+k//2]>>(4*(k%2)))&15;s=STEPS[index]
        diff=(s>>3)+((s>>2) if n&1 else 0)+((s>>1) if n&2 else 0)+(s if n&4 else 0)
        pred=max(-32768,min(32767,pred+(-diff if n&8 else diff)))
        index=max(0,min(88,index+[-1,-1,-1,-1,2,4,6,8][n&7]));samples.append(pred)
    return samples

def packets(data):
    out=[];at=0
    while at<len(data):
        h=data[at:at+48];assert len(h)==48 and h[:4]==b'BCA1' and h[4]==1 and h[7]==2
        count,n=struct.unpack_from('<HH',h,24);p=data[at+48:at+48+n]
        assert zlib.crc32(h[:44])==struct.unpack_from('<I',h,44)[0] and zlib.crc32(p)==struct.unpack_from('<I',h,40)[0]
        row=dict(kind=h[5],direction=h[6],session=struct.unpack_from('<I',h,8)[0],sequence=struct.unpack_from('<I',h,12)[0],index=struct.unpack_from('<I',h,16)[0],rate=struct.unpack_from('<I',h,20)[0],count=count,lost=struct.unpack_from('<I',h,28)[0],tick=struct.unpack_from('<I',h,32)[0],flags=struct.unpack_from('<I',h,36)[0],encoded=p)
        row['samples']=decode_block(p,count) if h[5]==1 else []
        out.append(row);at+=48+n
    assert at==len(data);return out

class Machine(Base):
    def __init__(self,heap_size=0x7800):
        self.gate=NativeSizeGate();self.attempts=[];self.fail_data_at=None;self.data_calls=0
        self.critical_run=0;self.max_critical_run=0;self.profile_critical=False
        self.preempt_state=0;self.preempt_action=None;self.preempted=False
        super().__init__(heap_size,out=OUT)
    def hook(self,u,at,size,unused):
        if self.profile_critical:
            if u.reg_read(UC_ARM_REG_PRIMASK):self.critical_run+=1;self.max_critical_run=max(self.max_critical_run,self.critical_run)
            else:self.critical_run=0
        if self.preempt_state and not u.reg_read(UC_ARM_REG_PRIMASK) and self.get(self.preempt_state+36)==32:
            state=self.preempt_state;self.preempt_state=0;self.preempted=True
            if self.preempt_action=='stop':self.word(state+16,0)
            else:
                # Model a completed STOP + fresh START while the old hook is
                # descheduled. Its remaining samples must not enter session 456.
                u.mem_write(state,bytes(4340));u.mem_write(state,struct.pack('<5I',0x31414342,456,5,0,1))
        if at!=0x1021a844:return super().hook(u,at,size,unused)
        ptr=u.reg_read(UC_ARM_REG_R0);p=u.reg_read(UC_ARM_REG_R1);n=u.reg_read(UC_ARM_REG_R2)
        msg=bytes(u.mem_read(ptr,25));assert msg[:2]==b'\x44\0' and msg[12]==255
        payload=bytes(u.mem_read(p,n));self.attempts.append(payload)
        result=self.gate.check(n)
        if n>40:
            self.data_calls+=1
            if self.data_calls==self.fail_data_at:result=-520
        if not result:self.responses.append(payload)
        u.reg_write(UC_ARM_REG_R0,result&0xffffffff);u.reg_write(UC_ARM_REG_PC,u.reg_read(UC_ARM_REG_LR))
    def batch(self,ack,stop=False):
        at=len(self.responses);self.poll(ack,stop);return self.responses[at:]

def append(batch,stream,ack):
    assert 1<=len(batch)<=8
    for i,r in enumerate(batch):
        assert r[2]==0 and r[3]==2 and len(r)<=496
        serial=struct.unpack_from('<I',r,8)[0]
        assert bool(r[14]&4)==(i==len(batch)-1)
        if len(r)>16:
            assert serial==ack+1;stream.extend(r[16:]);ack=serial
        else:assert serial==ack
    return ack

def simulate(intervals,seconds=5,rate=16000):
    m=Machine();assert m.start(seconds=seconds)[2]==0;ack=0;stream=bytearray();next_poll=0;poll=0
    chunk=rate*75//10000;source=[[],[]]
    for at in range(0,rate*seconds,chunk):
        m.tick=(0xffff0000+at*16000//rate)&0xffffffff
        for d,f in [(0,440),(1,880)]:
            values=[int(10000*math.sin(2*math.pi*f*(at+i)/rate)) for i in range(min(chunk,rate*seconds-at))]
            source[d].extend(values);m.capture(d,values)
        elapsed=at*1000/rate
        if elapsed>=next_poll:
            ack=append(m.batch(ack),stream,ack);next_poll=elapsed+intervals[poll%len(intervals)];poll+=1
    m.tick=(0xffff0000+seconds*16000+16)&0xffffffff
    for _ in range(20):
        batch=m.batch(ack);ack=append(batch,stream,ack)
        if batch[-1][14]&2:break
    final=m.batch(ack);assert len(final)==1 and len(final[0])==16 and final[0][14]==7
    return m,bytes(stream),packets(stream),source

class Tests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):build()
    def test_caps_heap_and_probe(self):
        m=Machine();r=m.request(0x7f30);self.assertEqual(r[16:20],b'R010');self.assertEqual(m.call('bca_context_bytes'),8560)
        at=len(m.responses);m.request(0x7f35);self.assertEqual(len(m.responses)-at,8)
        self.assertTrue(all(len(r)==496 and r[3]==2 for r in m.responses[at:]));self.assertEqual(m.alloc_calls,0)
        self.assertEqual(m.start()[2],0);self.assertGreaterEqual(m.get(m.get(0x200cad38)+8),12288)
        m=Machine(20000);self.assertEqual(m.start()[2],3);self.assertEqual(m.alloc_calls,0)
    def test_partial_block_stop_and_exact_retry_batch(self):
        m=Machine();m.start();m.capture(0,list(range(121)));m.capture(1,[-i for i in range(121)])
        batch=m.batch(0,True);self.assertEqual(m.batch(0,True),batch)
        data=bytearray();ack=append(batch,data,0);rows=packets(data)
        self.assertEqual([r['kind'] for r in rows],[1,1,2,2]);self.assertEqual([r['count'] for r in rows[:2]],[121,121])
        self.assertEqual(m.batch(ack)[0][14],7)
    def test_mid_batch_failure_replays_all_original_bytes(self):
        m=Machine();m.start()
        for _ in range(8):
            for d in (0,1):m.capture(d,[2000]*240)
        m.fail_data_at=2;failed=m.batch(0);self.assertEqual(failed[-1][2],6)
        first=failed[0];m.fail_data_at=None;retry=m.batch(0)
        self.assertEqual(retry[0],first);self.assertGreater(len(retry),2)
        self.assertEqual(m.batch(0),retry);self.assertEqual(m.batch(1)[0][2],5)
    def test_owner_duration_watchdog_and_fault(self):
        m=Machine();m.start();self.assertEqual(m.poll(0,peer=b'OTHER!')[2],4)
        self.assertEqual(m.start(456)[2],2)
        m.capture(0,[9]*120);m.advance(1001);m.capture(1,[4]*120)
        rows=packets(b''.join(r[16:] for r in m.batch(0)))
        self.assertEqual(sum(r['count'] for r in rows),120)
        m=Machine();m.start();m.word(0x200554b4,44100);m.capture(1,[1,2,3,4]);self.assertEqual(packets(b''.join(r[16:] for r in m.batch(0)))[-1]['flags'],8)
        self.assertEqual(struct.unpack('<4i',m.u.mem_read(0x201d2000,16)),(256,512,768,1024))
    def test_interruptible_encoder_rechecks_stop_and_session(self):
        for action in ('stop','restart'):
            m=Machine();m.start();state=m.get(0x20052808)+80
            self.assertEqual(m.get(state),0x31414342)
            m.preempt_state=state;m.preempt_action=action;m.capture(0,[12000,-12000]*720)
            self.assertTrue(m.preempted)
            self.assertEqual(m.get(state+36),32 if action=='stop' else 0)
            if action=='stop':
                rows=packets(b''.join(r[16:] for r in m.batch(0,True)))
                self.assertEqual(sum(r['count'] for r in rows),32)
            else:
                self.assertEqual(m.get(state+4),456);self.assertEqual(m.get(state+16),1)
                m.capture(0,[2000]*120);self.assertEqual(m.get(state+36),120)
    def test_five_seconds_both_channels_no_loss_at_150ms_batches(self):
        m,data,rows,source=simulate([150])
        self.assertEqual([r['lost'] for r in rows if r['kind']==2],[0,0])
        self.assertEqual(sum(r['count'] for r in rows),160000)
        self.assertLess(len(data),116000)
        profile=Machine();profile.start();profile.profile_critical=True;profile.capture(0,[10000,-10000]*720)
        m.max_critical_run=profile.max_critical_run;self.assertLess(m.max_critical_run,6000)
        quality=[]
        for d in (0,1):
            decoded=sum((r['samples'] for r in rows if r['direction']==d),[])
            self.assertEqual(len(decoded),80000)
            err=sum((a-b)**2 for a,b in zip(decoded[240:],source[d][240:]));energy=sum(x*x for x in source[d][240:])
            snr=10*math.log10(energy/err);self.assertGreater(snr,20);quality.append(snr)
            (OUT/f'synthetic-decoded-{d}.pcm').write_bytes(struct.pack('<'+'h'*len(decoded),*decoded))
        (OUT/'synthetic-native-path.bca').write_bytes(data)
        (OUT/'throughput-verification.json').write_text(json.dumps(dict(simulated=True,hardware_tested=False,seconds=5,rate_hz=16000,channels=2,host_poll_interval_ms=150,reply_window=8,data_bytes=len(data),received_samples=160000,dropped_samples=0,codec_snr_db=quality,max_interrupt_masked_arm_instructions=m.max_critical_run,interrupt_profile_callback_samples=1440,context_bytes=8560),indent=2)+'\n')
    def test_jitter_and_narrowband_no_loss_but_overload_reported(self):
        for intervals,rate in [([30,120,60,150,75],16000),([150],8000)]:
            _,_,rows,_=simulate(intervals,seconds=2,rate=rate)
            self.assertEqual(sum(r['lost'] for r in rows if r['kind']==2),0)
            self.assertEqual(sum(r['count'] for r in rows),rate*4)
        _,_,rows,_=simulate([300],seconds=2)
        self.assertGreater(sum(r['lost'] for r in rows if r['kind']==2),0)
    def test_ffmpeg_independently_decodes_real_compiled_blocks(self):
        ffmpeg=shutil.which('ffmpeg');self.assertIsNotNone(ffmpeg)
        _,data,rows,_=simulate([60],seconds=1)
        blocks=[r for r in rows if r['kind']==1 and r['count']==240][:12]
        # WAVE IMA sees the zero padded final nibble as sample 241. Discard only
        # that documented pad sample for each independent 124-byte block.
        encoded=b''.join(r['encoded'] for r in blocks);fmt=struct.pack('<HHIIHHHH',0x11,1,16000,16000*124//241,124,4,2,241)
        body=b'WAVEfmt '+struct.pack('<I',len(fmt))+fmt+b'fact'+struct.pack('<II',4,len(blocks)*241)+b'data'+struct.pack('<I',len(encoded))+encoded
        wav=OUT/'synthetic-ima-oracle.wav';wav.write_bytes(b'RIFF'+struct.pack('<I',len(body))+body)
        pcm=OUT/'synthetic-ima-oracle.pcm'
        subprocess.run([ffmpeg,'-v','error','-y','-i',str(wav),'-f','s16le',str(pcm)],check=True)
        decoded=struct.unpack('<'+'h'*(pcm.stat().st_size//2),pcm.read_bytes())
        self.assertEqual(len(decoded),len(blocks)*241)
        for k,r in enumerate(blocks):self.assertEqual(list(decoded[k*241:k*241+240]),r['samples'])

if __name__=='__main__':
    r=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(Tests))
    (OUT/'verification.json').write_text(json.dumps(dict(passed=r.wasSuccessful(),tests=r.testsRun,failures=len(r.failures),errors=len(r.errors),device_accessed=False),indent=2)+'\n')
    sys.exit(not r.wasSuccessful())
