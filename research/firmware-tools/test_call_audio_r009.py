"""R009 compiled ARM tests, including the real stock TX-size comparison.

Radio/queue/thread/timer/mutex remain simulated. These are NOT hardware results.
The gate executes AZD2 0x1023fc6a..0x1023fd3a with explicit limit/overhead inputs;
it stops before logging or enqueueing. The phone's negotiated limit is unknown.
"""
import json, struct, unittest, sys, math
from build_call_audio_r009 import ROOT, OUT, build
from test_call_audio_r008 import Machine as BaseMachine, packets
from unicorn import Uc, UC_ARCH_ARM, UC_MODE_THUMB, UC_MODE_MCLASS, UC_HOOK_CODE
from unicorn.arm_const import *

class NativeSizeGate:
    def __init__(self):
        self.u=Uc(UC_ARCH_ARM,UC_MODE_THUMB|UC_MODE_MCLASS)
        self.u.mem_map(0x10020000,0x8a0000)
        self.u.mem_write(0x10020000,(ROOT/'FOTA_R640XXU0AZD2.bin').read_bytes()[28:-4])
        self.u.mem_map(0x20000000,0x1000)
        self.u.hook_add(UC_HOOK_CODE,self.hook)
    def hook(self,u,at,size,_):
        if at in (0x1023fdba,0x1023fd3c,0x1023fc92):
            self.result=struct.unpack('<i',u.mem_read(0x20000054,4))[0]
            u.emu_stop()
    def check(self,length,limit=658,overhead=8):
        u=self.u;u.mem_write(0x20000000,bytes(0x100))
        for off,value in [(0x40,length),(0x6e,limit),(0x6c,overhead)]:
            u.mem_write(0x20000000+off,struct.pack('<H',value))
        u.reg_write(UC_ARM_REG_R7,0x20000000);self.result=None
        u.emu_start(0x1023fc6b,0x1023fdba,count=1000)
        # Unicorn's end address is reached before the hook for the accepted path.
        if u.reg_read(UC_ARM_REG_PC)==0x1023fdba:self.result=0
        assert self.result is not None
        return self.result

class Machine(BaseMachine):
    def __init__(self,heap_size=0x7800,limit=658):
        self.limit=limit;self.gate=NativeSizeGate();self.attempts=[]
        super().__init__(heap_size,out=OUT)
    def hook(self,u,at,size,unused):
        if at!=0x1021a844:return super().hook(u,at,size,unused)
        ptr=u.reg_read(UC_ARM_REG_R0);p=u.reg_read(UC_ARM_REG_R1);n=u.reg_read(UC_ARM_REG_R2)
        msg=bytes(u.mem_read(ptr,25));assert msg[:2]==b'\x44\0' and msg[12]==255
        payload=bytes(u.mem_read(p,n));self.attempts.append(payload)
        result=self.gate.check(n,self.limit)
        if not result:result=self.send_result
        if not result:self.responses.append(payload)
        u.reg_write(UC_ARM_REG_R0,result&0xffffffff)
        u.reg_write(UC_ARM_REG_PC,u.reg_read(UC_ARM_REG_LR))

class Tests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):build()
    def test_actual_stock_gate_rejects_r008_and_accepts_r009(self):
        gate=NativeSizeGate()
        self.assertEqual(gate.check(960),-520)
        self.assertEqual(gate.check(496),0)
        self.assertEqual(gate.check(650),0)
        self.assertEqual(gate.check(651),-520)
        self.assertEqual(gate.check(496,504),0)
        self.assertEqual(gate.check(496,503),-520)
        self.assertEqual(gate.check(16,7),-514)
        self.assertEqual(gate.check(960,1024),0) # not a universal R008 rejection
    def test_r008_first_poll_reproduces_silence_under_limited_transport(self):
        class OldMachine(Machine):
            def __init__(self):
                self.limit=658;self.gate=NativeSizeGate();self.attempts=[]
                BaseMachine.__init__(self) # existing deployed image, never rebuild
        m=OldMachine();self.assertEqual(m.start()[2],0)
        m.capture(0,[1]*240);m.capture(1,[2]*240)
        self.assertIsNone(m.poll(0));self.assertEqual(len(m.attempts[-1]),960)
        self.assertIsNone(m.poll(0)) # preserved, but still too large
    def test_caps_real_heap_and_forwarding(self):
        m=Machine();r=m.request(0x7f30)
        self.assertEqual(r[16:20],b'R009');self.assertEqual(struct.unpack_from('<I',r,28)[0],5428)
        self.assertEqual(m.alloc_calls,0);self.assertEqual(m.start()[2],0)
        self.assertEqual(m.alloc_calls,1);self.assertGreaterEqual(m.get(m.get(0x200cad38)+8),12288)
        m.request(0x200);self.assertEqual(m.forwarded,1)
        m=Machine(0x4000);self.assertEqual(m.start()[2],3);self.assertEqual(m.alloc_calls,0)
    def test_transport_probe_has_no_capture_or_allocation(self):
        m=Machine();r=m.request(0x7f35)
        self.assertEqual(len(r),496);self.assertEqual(r[2],0)
        self.assertEqual(r[16:],bytes([0x5a])+bytes(478)+bytes([0xa5]))
        self.assertEqual(m.alloc_calls,0);self.assertEqual(m.get(0x20052808),0)
        self.assertEqual(m.request(0x7f35,b'bad')[2],1)
    def test_send_failure_short_diagnostic_retains_exact_retry(self):
        m=Machine();m.start();m.capture(0,list(range(240)));m.capture(1,[-i for i in range(240)])
        m.limit=100
        error=m.poll(0);cached=m.attempts[-2]
        self.assertEqual(len(cached),496);self.assertEqual(error[2],6)
        self.assertEqual(struct.unpack_from('<iI',error,16),(-520,496))
        diag=m.request(0x7f34)
        self.assertEqual(struct.unpack_from('<IIiII',diag,20),(3,496,-520,1,2))
        m.limit=658;self.assertEqual(m.poll(0),cached);self.assertEqual(m.poll(0),cached)
    def test_probe_reports_rejection_without_allocating(self):
        m=Machine(limit=100);r=m.request(0x7f35)
        self.assertEqual(r[2],6);self.assertEqual(len(r),24);self.assertEqual(m.alloc_calls,0)
        self.assertEqual(m.request(0x7f34)[20:24],bytes(4))
    def test_fragmentation_both_directions_retry_end_and_ack(self):
        m=Machine();m.start();values=[list(range(240)),[-i for i in range(240)]]
        for d in range(2):m.capture(d,values[d])
        first=m.poll(0);self.assertEqual(len(first),496);self.assertEqual(m.poll(0),first)
        self.assertEqual(m.poll(33)[2],5)
        stream=bytearray(first[16:]);ack=1
        for _ in range(8):
            r=m.poll(ack,True);self.assertLessEqual(len(r),496)
            stream+=r[16:];ack=struct.unpack_from('<I',r,8)[0]
            if r[14]&2:break
        rows=packets(stream);self.assertEqual([p['kind'] for p in rows],[1,1,2,2])
        for d in range(2):self.assertEqual(rows[d]['samples'],values[d])
        r=m.poll(ack);self.assertEqual(len(r),16);self.assertEqual(r[14]&3,3)
        self.assertEqual(m.start(456)[2],0);self.assertEqual(m.alloc_calls,1)
    def test_owner_lease_clock_and_fault(self):
        m=Machine();m.start();self.assertEqual(m.poll(0,peer=b'OTHER!')[2],4)
        m.capture(0,[7]*240);m.poll(0);m.advance(1500);self.assertEqual(m.start(456)[2],2)
        m.advance(600);self.assertEqual(m.start(456)[2],0)
        m=Machine();m.start();m.advance(900);m.poll(0);m.advance(200)
        m.capture(0,[7]*120);r=m.poll(0);self.assertEqual(packets(r[16:])[0]['tick'],1100000)
        m.advance(1001);m.capture(1,[9]*120);r=m.poll(1);self.assertEqual(r[14]&3,3)
        m=Machine();m.start();m.word(0x200554b4,44100);m.capture(1,[1,2,3,4]);r=m.poll(0)
        self.assertEqual(packets(r[16:])[-1]['flags'],8)
        self.assertEqual(struct.unpack('<4i',m.u.mem_read(0x201d2000,16)),(256,512,768,1024))
    def test_outer_dispatch_and_probe_preserves_active_state(self):
        m=Machine();m.request(0x7f35);m.responses=[];m.call(0x10214694,0,0x201f1000)
        self.assertEqual(len(m.responses[-1]),496)
        m.start();m.capture(0,[9]*240);first=m.poll(0)
        m.request(0x7f35);m.request(0x7f34);self.assertEqual(m.poll(0),first)
    def test_two_second_compiled_stereo_fixture(self):
        m=Machine();m.start(seconds=2);ack=0;stream=bytearray()
        for at in range(0,32000,240):
            m.tick=(0xffff0000+at)&0xffffffff
            for d,f in [(0,440),(1,880)]:m.capture(d,[int(10000*math.sin(2*math.pi*f*(at+i)/16000)) for i in range(min(240,32000-at))])
            for _ in range(3):
                r=m.poll(ack);stream+=r[16:];ack=struct.unpack_from('<I',r,8)[0]
        m.advance(30)
        for _ in range(8):
            r=m.poll(ack);stream+=r[16:];ack=struct.unpack_from('<I',r,8)[0]
            if r[14]&2:break
        rows=packets(stream);self.assertEqual(sum(p['count'] for p in rows),64000)
        self.assertEqual(sum(p['kind']==2 for p in rows),2)
        (OUT/'synthetic-native-path.bca').write_bytes(stream)
        (OUT/'test-replies.json').write_text(json.dumps(dict(note='SYNTHETIC; real compiled R009, stock heap/RX/size comparison, radio and platform services simulated',context_bytes=m.call('bca_context_bytes'),state_bytes=m.call('bca_state_bytes')),indent=2)+'\n')

if __name__=='__main__':
    r=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(Tests))
    (OUT/'verification.json').write_text(json.dumps(dict(passed=r.wasSuccessful(),tests=r.testsRun,failures=len(r.failures),errors=len(r.errors),device_accessed=False,stock_size_check_executed=True,phone_mtu_measured=False),indent=2)+'\n')
    sys.exit(not r.wasSuccessful())
