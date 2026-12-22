"""Execute compiled ARM capture code, with bounded synthetic audio only."""
import binascii,json,math,struct,sys,unittest
from pathlib import Path
from build_call_audio_core import OUT,ROOT,build
sys.path.insert(0,str(ROOT/'tools/pydeps'))
from unicorn import Uc,UC_ARCH_ARM,UC_MODE_THUMB,UC_MODE_MCLASS,UC_PROT_READ,UC_PROT_ALL,UC_HOOK_CODE
from unicorn.arm_const import *

class Machine:
    def __init__(self):
        self.u=Uc(UC_ARCH_ARM,UC_MODE_THUMB|UC_MODE_MCLASS)
        self.u.mem_map(0x11000000,0x20000);self.u.mem_write(0x11000000,(OUT/'capture-test.bin').read_bytes())
        self.u.mem_map(0x20200000,0x20000);self.state=0x20201000;self.pcm=0x20210000;self.out=0x20211000
        self.symbols=json.loads((OUT/'symbols.json').read_text());self.instructions=0
        self.u.hook_add(UC_HOOK_CODE,lambda *args:setattr(self,'instructions',self.instructions+1))
        self.size=self.call('bca_state_bytes');self.u.mem_write(self.state-16,b'A'*16);self.u.mem_write(self.state+self.size,b'Z'*16)
    def call(self,name,*args):
        sp=0x2021f000;self.u.reg_write(UC_ARM_REG_SP,sp);self.u.reg_write(UC_ARM_REG_LR,0x11010001)
        for r,v in zip([UC_ARM_REG_R0,UC_ARM_REG_R1,UC_ARM_REG_R2,UC_ARM_REG_R3],args):self.u.reg_write(r,v)
        for i,v in enumerate(args[4:]):self.u.mem_write(sp+i*4,struct.pack('<I',v))
        before=self.instructions;self.u.emu_start(self.symbols[name]|1,0x11010000,count=2000000)
        if self.u.reg_read(UC_ARM_REG_PC)!=0x11010000:raise RuntimeError('ARM function did not return within budget')
        self.last_instructions=self.instructions-before;return self.u.reg_read(UC_ARM_REG_R0)
    def start(self,session=123,seconds=2,tick=1000):return self.call('bca_start',self.state,session,seconds,tick)
    def capture(self,d,samples,rate=16000,tick=1000):
        self.u.mem_protect(self.pcm,0x1000,UC_PROT_ALL)
        self.u.mem_write(self.pcm,struct.pack('<'+'h'*len(samples),*samples));self.u.mem_protect(self.pcm,0x1000,UC_PROT_READ)
        return self.call('bca_capture',self.state,d,self.pcm,len(samples),rate,tick)
    def poll(self):
        n=self.call('bca_poll',self.state,self.out,528)
        return bytes(self.u.mem_read(self.out,n)) if n else b''
    def drain(self):
        out=[]
        while p:=self.poll():out.append(p)
        return out
    def guards(self):
        assert self.u.mem_read(self.state-16,16)==b'A'*16 and self.u.mem_read(self.state+self.size,16)==b'Z'*16

def decode(p):
    assert p[:8]==b'BCA1\x01'+p[5:7]+b'\x01'
    assert binascii.crc32(p[:44])&0xffffffff==struct.unpack_from('<I',p,44)[0]
    assert binascii.crc32(p[48:])&0xffffffff==struct.unpack_from('<I',p,40)[0]
    session,seq,index,rate=struct.unpack_from('<IIII',p,8)
    count,size=struct.unpack_from('<HH',p,24);lost,tick,flags=struct.unpack_from('<III',p,28)
    assert len(p)==48+size and size==count*2
    return dict(kind=p[5],direction=p[6],session=session,sequence=seq,index=index,rate=rate,count=count,lost=lost,tick=tick,flags=flags,samples=list(struct.unpack('<'+'h'*count,p[48:])))

class CoreTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):build()
    def test_two_directions_roundtrip_and_end(self):
        m=Machine();self.assertLess(m.size,10000);self.assertEqual(m.start(),1)
        near=[i-120 for i in range(240)];far=[120-i for i in range(240)]
        for d,p in enumerate([near,far]):self.assertEqual(m.capture(d,p),240)
        rows=[decode(p) for p in m.drain()];self.assertEqual([r['samples'] for r in rows],[near,far])
        m.call('bca_stop',m.state);ends=[decode(p) for p in m.drain()]
        self.assertEqual([(r['kind'],r['direction'],r['index']) for r in ends],[(2,0,240),(2,1,240)])
        m.guards();self.assertEqual(m.u.reg_read(UC_ARM_REG_PRIMASK),0)
    def test_ring_overflow_preserves_cursor_and_counts_loss(self):
        m=Machine();m.start()
        for i in range(10):m.capture(0,[i]*240,tick=1000+i*15000)
        rows=[decode(p) for p in m.drain()];self.assertEqual(len(rows),8)
        m.capture(0,[11]*240,tick=151000);r=decode(m.poll())
        self.assertEqual((r['index'],r['lost'],r['sequence']),(2400,480,10))
        m.guards()
    def test_bounds_stopped_and_rate_change(self):
        m=Machine();self.assertEqual(m.capture(0,[1]*240),0);self.assertEqual(m.start(seconds=31),0)
        m.start();self.assertEqual(m.start(),0);self.assertEqual(m.capture(2,[1]),0)
        self.assertEqual(m.capture(0,[1],rate=44100),0);self.assertEqual(m.call('bca_poll',m.state,m.out,527),0)
        m.capture(0,[1]*240);self.assertEqual(m.capture(0,[1]*240,rate=8000),0)
        rows=[decode(p) for p in m.drain()];self.assertEqual(rows[-2]['flags'],1);m.guards()
    def test_wrapping_clock_and_duration_cap(self):
        m=Machine();m.u.reg_write(UC_ARM_REG_PRIMASK,1);m.start(seconds=1,tick=0xfffff000)
        m.capture(0,[1]*240,tick=0x1000);r=decode(m.poll());self.assertEqual(r['tick'],8192)
        for i in range(100):m.capture(1,[2]*240,rate=8000,tick=(0xfffff000+i*30000)&0xffffffff);m.drain()
        m.call('bca_stop',m.state);r=[decode(p) for p in m.drain() if p[6]==1][0]
        self.assertEqual(r['index'],8000);self.assertEqual(m.u.reg_read(UC_ARM_REG_PRIMASK),1);m.guards()
    def test_synthetic_fixture_for_real_receivers(self):
        m=Machine();m.start(seconds=2);packets=[]
        for at in range(0,32000,240):
            count=min(240,32000-at)
            for d,freq in [(0,440),(1,880)]:
                pcm=[int(10000*math.sin(2*math.pi*freq*(at+i)/16000)) for i in range(count)]
                m.capture(d,pcm,tick=1000+at*1000000//16000)
            packets+=m.drain()
        m.call('bca_stop',m.state);packets+=m.drain()
        out=ROOT/'call-audio/synthetic-two-directions.bca';out.write_bytes(b''.join(packets))
        (ROOT/'call-audio/synthetic-fixture.json').write_text(json.dumps(dict(source='Synthetic tones passed through compiled ARM capture core in Unicorn',not_device_audio=True,near_hz=440,far_hz=880,seconds=2,rate=16000,packets=len(packets)),indent=2)+'\n')
        self.assertEqual(sum(decode(p)['count'] for p in packets),64000);m.guards()
    def test_mixed_rate_fixture(self):
        m=Machine();m.start(seconds=1);packets=[]
        for block in range(100):
            for d,rate in [(0,8000),(1,32000)]:
                count=rate//100;at=block*count
                pcm=[int(9000*math.sin(2*math.pi*1000*(at+i)/rate)) for i in range(count)]
                m.capture(d,pcm,rate=rate,tick=1000+block*10000)
            packets+=m.drain()
        m.call('bca_stop',m.state);packets+=m.drain()
        (ROOT/'call-audio/synthetic-mixed-rates.bca').write_bytes(b''.join(packets))
        for d,rate in [(0,8000),(1,32000)]:self.assertEqual(sum(decode(p)['count'] for p in packets if p[6]==d),rate)
        m.guards()

if __name__=='__main__':
    r=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(CoreTests))
    (ROOT/'call-audio/core-verification.json').write_text(json.dumps(dict(tests=r.testsRun,passed=r.wasSuccessful(),device_accessed=False,full_firmware_emulated=False),indent=2)+'\n')
    raise SystemExit(0 if r.wasSuccessful() else 1)
