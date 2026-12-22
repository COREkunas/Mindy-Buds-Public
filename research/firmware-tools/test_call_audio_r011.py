"""Execute the compiled candidate with stock heap/RX/size gate.
Radio timing is a declared simulation, never a hardware throughput claim.
"""
import json,struct,unittest,sys,math,zlib,subprocess,shutil
from build_call_audio_r011 import ROOT,OUT,build
from test_call_audio_r009 import NativeSizeGate
from test_call_audio_r008 import Machine as Base
from unicorn.arm_const import *
from unicorn import UC_HOOK_CODE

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
        h=data[at:at+48];assert len(h)==48 and h[:4]==b'BCA1' and h[4]==1 and h[7]==3
        count,n=struct.unpack_from('<HH',h,24);p=data[at+48:at+48+n]
        assert zlib.crc32(h[:44])==struct.unpack_from('<I',h,44)[0] and zlib.crc32(p)==struct.unpack_from('<I',h,40)[0]
        row=dict(kind=h[5],direction=h[6],session=struct.unpack_from('<I',h,8)[0],sequence=struct.unpack_from('<I',h,12)[0],index=struct.unpack_from('<I',h,16)[0],rate=struct.unpack_from('<I',h,20)[0],count=count,lost=struct.unpack_from('<I',h,28)[0],tick=struct.unpack_from('<I',h,32)[0],flags=struct.unpack_from('<I',h,36)[0],encoded=p)
        row['samples']=decode_block(p,count) if h[5]==1 else []
        out.append(row);at+=48+n
    assert at==len(data);return out


FILTER=json.loads((OUT/'filter-design.json').read_text())['taps_q15']
def filtered_reference(values):
    history=[0]*62+values
    return [max(-32768,min(32767,sum(history[n+62-j]*q for j,q in enumerate(FILTER))>>15)) for n in range(1,len(values),2)]

class Machine(Base):
    def __init__(self,heap_size=0x7800):
        self.gate=NativeSizeGate();self.attempts=[];self.fail_data_at=None;self.data_calls=0
        self.critical_run=0;self.max_critical_run=0;self.profile_critical=False
        self.preempt_state=0;self.preempt_action=None;self.preempted=False
        super().__init__(heap_size,out=OUT)
        self.u.hook_del(self.code_hook)
        for address in [0x1033e3d8,0x1033dce8,0x10055718,0x1031f370,0x1031f3dc,0x1018de50,0x1021a844,0x10216924,0x1008db8c,0x10055dd0]:
            self.u.hook_add(UC_HOOK_CODE,self.hook,begin=address,end=address)
    def observe(self,u,at,size,unused):
        if self.profile_critical:
            if u.reg_read(UC_ARM_REG_PRIMASK):self.critical_run+=1;self.max_critical_run=max(self.max_critical_run,self.critical_run)
            else:self.critical_run=0
        if self.preempt_state and not u.reg_read(UC_ARM_REG_PRIMASK) and self.get(self.preempt_state+36)==32:
            state=self.preempt_state;self.preempt_state=0;self.preempted=True
            if self.preempt_action=='stop':self.word(state+16,0)
            else:
                # Model a completed STOP + fresh START while the old hook is
                # descheduled. Its remaining samples must not enter session 456.
                u.mem_write(state,bytes(4932));u.mem_write(state,struct.pack('<5I',0x31414342,456,5,0,1))
    def hook(self,u,at,size,unused):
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
    m=Machine();m.word(0x200554a0,rate);m.word(0x200554b4,rate);assert m.start(seconds=seconds)[2]==0;ack=0;stream=bytearray();next_poll=0;poll=0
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


def simulate_measured_radio(scale=1.0,host_jitter=(0,10,20,30),fail_once=False):
    """Audio continues while a reply group travels to the host. Latencies come
    from the two actual R010 active-call probes, indexed by reply count. This
    models delayed host ACKs, not only a periodic instantaneous drain.
    Native queueing and CPU scheduling remain explicitly simulated.
    """
    traces=[json.loads((OUT.parent/'r010'/f'call-speed-{s}.json').read_text())['tx_completion_to_each_rx_completion_ms'] for s in ('first','repeat')]
    m=Machine();m.start();m.fail_data_at=2 if fail_once else None
    ack=0;stream=bytearray();now=0;at=0;next_audio=0;next_poll=0;arrival=math.inf;pending=None;exchanges=[]
    def clock(ms):m.tick=(0xffff0000+int(ms*16))&0xffffffff
    while now<10000:
        now=min(next_audio,next_poll,arrival);clock(now)
        if now==next_audio:
            for d,f in ((0,440),(1,880)):
                m.capture(d,[int(10000*math.sin(2*math.pi*f*(at+i)/16000)) for i in range(min(120,80000-at))])
            at+=120;next_audio=at/16 if at<80000 else math.inf
        if now==next_poll:
            pending=m.batch(ack);n=len(exchanges)
            delay=traces[n%2][len(pending)-1]*scale+host_jitter[n%len(host_jitter)]
            arrival=now+delay;next_poll=math.inf
            exchanges.append(dict(start_ms=now,finish_ms=arrival,replies=len(pending),status=pending[-1][2]))
        if now==arrival:
            if pending[-1][2]==6:
                next_poll=now+10
            else:
                ack=append(pending,stream,ack)
                if pending[-1][14]==7 and len(pending)==1 and len(pending[0])==16:break
                next_poll=now+(5 if all(len(r)==16 for r in pending) else 0)
            pending=None;arrival=math.inf
    else:raise AssertionError('Delayed transport did not finish')
    rows=packets(stream)
    return bytes(stream),rows,exchanges

class Tests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):build()
    def test_caps_heap_and_probe(self):
        m=Machine();r=m.request(0x7f30);self.assertEqual(r[16:20],b'R011');self.assertEqual(m.call('bca_context_bytes'),9544)
        at=len(m.responses);m.request(0x7f35);self.assertEqual(len(m.responses)-at,8)
        self.assertTrue(all(len(r)==496 and r[3]==2 for r in m.responses[at:]));self.assertEqual(m.alloc_calls,0)
        self.assertEqual(m.start()[2],0);self.assertGreaterEqual(m.get(m.get(0x200cad38)+8),12288)
        m=Machine(20000);self.assertEqual(m.start()[2],3);self.assertEqual(m.alloc_calls,0)
    def test_partial_block_stop_and_exact_retry_batch(self):
        m=Machine();m.start();m.capture(0,list(range(121)));m.capture(1,[-i for i in range(121)])
        batch=m.batch(0,True);self.assertEqual(m.batch(0,True),batch)
        data=bytearray();ack=append(batch,data,0);rows=packets(data)
        self.assertEqual([r['kind'] for r in rows],[1,1,2,2]);self.assertEqual([r['count'] for r in rows[:2]],[60,60])
        self.assertEqual(m.batch(ack)[0][14],7)
    def test_mid_batch_failure_replays_all_original_bytes(self):
        m=Machine();m.start()
        for _ in range(8):
            for d in (0,1):m.capture(d,[2000]*1440)
        m.fail_data_at=2;failed=m.batch(0);self.assertEqual(failed[-1][2],6)
        first=failed[0];m.fail_data_at=None;retry=m.batch(0)
        self.assertEqual(retry[0],first);self.assertGreater(len(retry),2)
        self.assertEqual(m.batch(0),retry);self.assertEqual(m.batch(1)[0][2],5)
    def test_owner_duration_watchdog_and_fault(self):
        m=Machine();m.start();self.assertEqual(m.poll(0,peer=b'OTHER!')[2],4)
        self.assertEqual(m.start(456)[2],2)
        m.capture(0,[9]*120);m.advance(1001);m.capture(1,[4]*120)
        rows=packets(b''.join(r[16:] for r in m.batch(0)))
        self.assertEqual(sum(r['count'] for r in rows),60)
        m=Machine();m.start();m.word(0x200554b4,44100);m.capture(1,[1,2,3,4]);self.assertEqual(packets(b''.join(r[16:] for r in m.batch(0)))[-1]['flags'],8)
        self.assertEqual(struct.unpack('<4i',m.u.mem_read(0x201d2000,16)),(256,512,768,1024))
    def test_interruptible_encoder_rechecks_stop_and_session(self):
        for action in ('stop','restart'):
            m=Machine();m.start();state=m.get(0x20052808)+80
            self.assertEqual(m.get(state),0x31414342)
            m.preempt_state=state;m.preempt_action=action;m.u.hook_add(UC_HOOK_CODE,m.observe);m.capture(0,[12000,-12000]*720)
            self.assertTrue(m.preempted)
            self.assertEqual(m.get(state+36),32 if action=='stop' else 0)
            if action=='stop':
                rows=packets(b''.join(r[16:] for r in m.batch(0,True)))
                self.assertEqual(sum(r['count'] for r in rows),32)
            else:
                self.assertEqual(m.get(state+4),456);self.assertEqual(m.get(state+16),1)
                m.capture(0,[2000]*120);self.assertEqual(m.get(state+36),60)
    def test_five_seconds_both_channels_no_loss_at_340ms_batches(self):
        m,data,rows,source=simulate([340])
        self.assertEqual([r['lost'] for r in rows if r['kind']==2],[0,0])
        self.assertEqual(sum(r['count'] for r in rows),80000)
        self.assertLess(len(data),45000)
        profile=Machine();profile.start();profile.profile_critical=True;profile.u.hook_add(UC_HOOK_CODE,profile.observe);profile.capture(0,[10000,-10000]*720);profile.capture(0,[10000,-10000]*720);profile.batch(0,True)
        m.max_critical_run=profile.max_critical_run;self.assertLess(m.max_critical_run,6000)
        quality=[]
        for d in (0,1):
            decoded=sum((r['samples'] for r in rows if r['direction']==d),[])
            self.assertEqual(len(decoded),40000)
            reference=filtered_reference(source[d]);err=sum((a-b)**2 for a,b in zip(decoded[1024:],reference[1024:]));energy=sum(x*x for x in reference[1024:])
            snr=10*math.log10(energy/err);self.assertGreater(snr,20);quality.append(snr)
            (OUT/f'synthetic-decoded-{d}.pcm').write_bytes(struct.pack('<'+'h'*len(decoded),*decoded))
        (OUT/'synthetic-native-path.bca').write_bytes(data)
        (OUT/'throughput-verification.json').write_text(json.dumps(dict(simulated=True,hardware_tested=False,seconds=5,rate_hz=8000,channels=2,host_poll_interval_ms=340,reply_window=8,data_bytes=len(data),received_samples=80000,dropped_samples=0,codec_snr_db=quality,max_interrupt_masked_arm_instructions=m.max_critical_run,interrupt_profile_callback_samples=1440,interrupt_profile_includes_full_packet_poll=True,context_bytes=9544),indent=2)+'\n')
    def test_jitter_and_narrowband_no_loss_but_overload_reported(self):
        for intervals,rate in [([295,340,360,310,350],16000),([340],8000)]:
            _,_,rows,_=simulate(intervals,seconds=2,rate=rate)
            self.assertEqual(sum(r['lost'] for r in rows if r['kind']==2),0)
            self.assertEqual(sum(r['count'] for r in rows),32000)
        _,_,rows,_=simulate([650],seconds=2)
        self.assertGreater(sum(r['lost'] for r in rows if r['kind']==2),0)
    def test_ffmpeg_independently_decodes_real_compiled_blocks(self):
        ffmpeg=shutil.which('ffmpeg');self.assertIsNotNone(ffmpeg)
        _,data,rows,_=simulate([60],seconds=1)
        blocks=[r for r in rows if r['kind']==1 and r['count']==1024][:12]
        # WAVE IMA sees the zero padded final nibble as sample 1025. Discard only
        # that documented pad sample for each independent 516-byte block.
        encoded=b''.join(r['encoded'] for r in blocks);fmt=struct.pack('<HHIIHHHH',0x11,1,8000,8000*516//1025,516,4,2,1025)
        body=b'WAVEfmt '+struct.pack('<I',len(fmt))+fmt+b'fact'+struct.pack('<II',4,len(blocks)*1025)+b'data'+struct.pack('<I',len(encoded))+encoded
        wav=OUT/'synthetic-ima-oracle.wav';wav.write_bytes(b'RIFF'+struct.pack('<I',len(body))+body)
        pcm=OUT/'synthetic-ima-oracle.pcm'
        subprocess.run([ffmpeg,'-v','error','-y','-i',str(wav),'-f','s16le',str(pcm)],check=True)
        decoded=struct.unpack('<'+'h'*(pcm.stat().st_size//2),pcm.read_bytes())
        self.assertEqual(len(decoded),len(blocks)*1025)
        for k,r in enumerate(blocks):self.assertEqual(list(decoded[k*1025:k*1025+1024]),r['samples'])
    def test_measured_call_latencies_ack_delay_and_retry_with_headroom(self):
        reports=[]
        for scale,retry in ((1.0,False),(1.1,False),(1.0,True)):
            data,rows,events=simulate_measured_radio(scale=scale,fail_once=retry)
            self.assertEqual([r['lost'] for r in rows if r['kind']==2],[0,0])
            self.assertEqual(sum(r['count'] for r in rows),80000)
            self.assertTrue(all(r['rate']==8000 and r['flags']==0 for r in rows))
            if retry:self.assertEqual(sum(e['status']==6 for e in events),1)
            reports.append(dict(simulated=True,latency_scale=scale,host_jitter_ms=[0,10,20,30],native_send_retry=retry,bytes=len(data),received_output_samples=80000,dropped_samples=0,complete_ms=events[-1]['finish_ms'],exchanges=events))
        (OUT/'measured-latency-replay.json').write_text(json.dumps(dict(hardware_tested=False,source_latency_evidence=['r010/call-speed-first.json','r010/call-speed-repeat.json'],cases=reports),indent=2)+'\n')
    def test_filter_response_odd_callbacks_and_original_audio_unchanged(self):
        responses={}
        for frequency in (1000,4000,6000):
            values=[int(12000*math.sin(2*math.pi*frequency*i/16000)) for i in range(4096)]
            encoded=[]
            for chunks in ([120],[1,119,121,7,511,1440]):
                m=Machine();m.start();at=0;k=0
                while at<len(values):
                    count=min(chunks[k%len(chunks)],len(values)-at);m.tick=(0xffff0000+at)&0xffffffff
                    m.capture(0,values[at:at+count])
                    self.assertEqual(bytes(m.u.mem_read(0x201d2000,count*2)),struct.pack('<'+'h'*count,*values[at:at+count]))
                    at+=count;k+=1
                rows=packets(b''.join(r[16:] for r in m.batch(0,True)))
                rows=[r for r in rows if r['direction']==0 and r['kind']==1]
                samples=sum((r['samples'] for r in rows),[]);self.assertEqual(len(samples),2048)
                reference=filtered_reference(values)
                for row in rows:self.assertEqual(row['samples'][0],reference[row['index']])
                encoded.append(b''.join(r['encoded'] for r in rows))
            self.assertEqual(encoded[0],encoded[1])
            responses[frequency]=math.sqrt(sum(v*v for v in samples[256:])/len(samples[256:]))
        self.assertGreater(responses[1000],7000)
        self.assertLess(responses[4000],responses[1000]/200)
        self.assertLess(responses[6000],responses[1000]/200)
        self.assertLess(sum(abs(c) for c in FILTER)*32768,2**31)
        (OUT/'filter-arm-verification.json').write_text(json.dumps(dict(compiled_arm_tested=True,decoded_rms_by_input_hz=responses,odd_callback_output_bit_exact=True,original_tx_audio_unchanged=True,anti_alias_min_attenuation_db=46),indent=2)+'\n')
    def test_supported_rates_rate_change_and_full_scale_bounds(self):
        for rate in (32000,48000):
            m=Machine();m.start();m.word(0x200554b4,rate);m.capture(1,[1,2,3,4])
            self.assertEqual(packets(b''.join(r[16:] for r in m.batch(0)))[-1]['flags'],8)
            self.assertEqual(struct.unpack('<4i',m.u.mem_read(0x201d2000,16)),(256,512,768,1024))
        m=Machine();m.start();m.capture(0,[32767]*1440);m.capture(0,[-32768]*1440)
        m.word(0x200554a0,8000);m.capture(0,[0]*120)
        rows=packets(b''.join(r[16:] for r in m.batch(0)))
        self.assertEqual(rows[-2]['flags'],1)
        self.assertEqual(sum(r['count'] for r in rows),1440)

if __name__=='__main__':
    r=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(Tests))
    (OUT/'verification.json').write_text(json.dumps(dict(passed=r.wasSuccessful(),tests=r.testsRun,failures=len(r.failures),errors=len(r.errors),device_accessed=False),indent=2)+'\n')
    sys.exit(not r.wasSuccessful())
