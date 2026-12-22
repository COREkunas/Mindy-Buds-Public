"""Offline wrapper ABI checks; real AZD2 RX conversion, mocked TX ramp/platform.
No device access, placement claim, full-firmware execution or hardware timing claim.
"""
import hashlib,json,struct,unittest
from test_call_audio_core import Machine,decode
from build_call_audio_core import ROOT,build
from audit_image import SOURCE_SHA
from unicorn import UC_HOOK_CODE,UC_PROT_ALL
from unicorn.arm_const import *

class HookMachine(Machine):
    def __init__(self):
        super().__init__();self.ramp_calls=[];self.ramp_return=0;self.available=True;self.tick=1000
        stock=(ROOT/'FOTA_R640XXU0AZD2.bin').read_bytes();assert hashlib.sha256(stock).hexdigest()==SOURCE_SHA
        self.u.mem_map(0x10020000,0x8a0000);self.u.mem_write(0x10020000,stock[28:-4])
        self.u.mem_map(0x20000000,0x140000)
        self.u.mem_write(0x2005549c,b'\x01');self.word(0x200554b0,0x20010000)
        self.word(0x200554a0,16000);self.word(0x200554b4,16000)
        self.word(0x20037a80+2*0x74+0x28,16);self.word(0x20037a80+2*0x74+0x34,1)
        self.u.hook_add(UC_HOOK_CODE,self.stub)
    def word(self,at,value):self.u.mem_write(at,struct.pack('<I',value))
    def stub(self,u,at,size,_):
        if at==0x11011000:u.reg_write(UC_ARM_REG_R0,self.state if self.available else 0)
        elif at==0x11011010:u.reg_write(UC_ARM_REG_R0,self.tick)
        elif at==0x1008db8c:
            args=[u.reg_read(r) for r in [UC_ARM_REG_R0,UC_ARM_REG_R1,UC_ARM_REG_R2,UC_ARM_REG_R3]]
            sp=u.reg_read(UC_ARM_REG_SP);args.append(struct.unpack('<I',u.mem_read(sp,4))[0]);self.ramp_calls.append(args)
            assert sp%8==0,'AAPCS stack misalignment at original ramp call'
            _,src,dst,n,_=args
            if self.ramp_return==0:
                pcm=struct.unpack('<'+'h'*(n//2),u.mem_read(src,n));u.mem_write(dst,struct.pack('<'+'h'*(n//2),*[s//2 for s in pcm]))
            u.reg_write(UC_ARM_REG_R0,self.ramp_return&0xffffffff)
        else:return
        u.reg_write(UC_ARM_REG_PC,u.reg_read(UC_ARM_REG_LR))
    def invoke(self,name,*args):
        registers=[UC_ARM_REG_R4,UC_ARM_REG_R5,UC_ARM_REG_R6,UC_ARM_REG_R7,UC_ARM_REG_R8,UC_ARM_REG_R9,UC_ARM_REG_R10,UC_ARM_REG_R11]
        for i,r in enumerate(registers):self.u.reg_write(r,0x44440000+i)
        result=self.call(name,*args)
        assert all(self.u.reg_read(r)==0x44440000+i for i,r in enumerate(registers)),'Callee-saved registers changed'
        assert self.u.reg_read(UC_ARM_REG_SP)==0x2021f000,'Unbalanced stack'
        self.guards();return result

class HookTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):build()
    def test_tx_abi_and_post_ramp_samples(self):
        m=HookMachine();m.start();pcm=[2*(i-120) for i in range(240)]
        m.u.mem_write(m.pcm,struct.pack('<240h',*pcm));dest=0x20212000
        self.assertEqual(m.invoke('bca_tx_ramp_hook',3,m.pcm,dest,480,1),0)
        self.assertEqual(m.ramp_calls,[[3,m.pcm,dest,480,1]])
        row=decode(m.poll());self.assertEqual(row['direction'],0);self.assertEqual(row['samples'],[v//2 for v in pcm])
        self.assertEqual(bytes(m.u.mem_read(m.pcm,480)),struct.pack('<240h',*pcm))
    def test_rx_copies_before_real_inplace_pcm16_expansion(self):
        for count in [1,2,3,4,7,120,240,480,1440]:
            m=HookMachine();m.start();pcm=[(i*7919)%65536-32768 for i in range(count)]
            m.u.mem_write(m.pcm,struct.pack('<'+'h'*count,*pcm));m.u.mem_write(m.pcm+count*4,b'Z'*16)
            m.invoke('bca_rx_expand_hook',m.pcm,m.pcm,count)
            actual=struct.unpack('<'+'i'*count,m.u.mem_read(m.pcm,count*4));self.assertEqual(list(actual),[v*256 for v in pcm])
            rows=[decode(p) for p in m.drain()];self.assertEqual([s for row in rows for s in row['samples']],pcm)
            self.assertTrue(all(r['direction']==1 for r in rows));self.assertEqual(bytes(m.u.mem_read(m.pcm+count*4,16)),b'Z'*16)
    def test_disabled_and_failed_hooks_preserve_original_call(self):
        m=HookMachine();m.start();m.available=False;m.u.mem_write(m.pcm,struct.pack('<4h',10,20,30,40))
        m.invoke('bca_rx_expand_hook',m.pcm,m.pcm,4);self.assertEqual(m.poll(),b'')
        self.assertEqual(struct.unpack('<4i',m.u.mem_read(m.pcm,16)),(2560,5120,7680,10240))
        m.available=True;m.ramp_return=-3
        self.assertEqual(m.invoke('bca_tx_ramp_hook',3,m.pcm,0x20212000,8,1),0xfffffffd)
        self.assertEqual(len(m.ramp_calls),1);self.assertEqual(decode(m.poll())['flags'],8)
    def test_rate_source_and_no_assumed_pcm_for_other_ramp_formats(self):
        m=HookMachine();m.start();m.word(0x200554b4,32000);m.u.mem_write(m.pcm,struct.pack('<4h',1,2,3,4))
        m.invoke('bca_rx_expand_hook',m.pcm,0x20212000,4);self.assertEqual(decode(m.poll())['rate'],32000)
        m.word(0x20037a80+2*0x74+0x28,24)
        m.invoke('bca_tx_ramp_hook',3,m.pcm,0x20212000,8,1);self.assertEqual(decode(m.poll())['flags'],8)
    def test_interrupt_work_excludes_crc(self):
        m=Machine();m.start();stats={'masked':0,'unmasked':0}
        m.u.hook_add(UC_HOOK_CODE,lambda u,*_:stats.__setitem__('masked' if u.reg_read(UC_ARM_REG_PRIMASK) else 'unmasked',stats['masked' if u.reg_read(UC_ARM_REG_PRIMASK) else 'unmasked']+1))
        m.capture(0,[10]*240);capture=dict(stats)
        stats.update(masked=0,unmasked=0);m.poll();poll=dict(stats)
        self.assertLess(capture['masked'],8000);self.assertLess(poll['masked'],8000)
        self.assertGreater(poll['unmasked'],poll['masked']*2)
        (ROOT/'call-audio/instruction-counts.json').write_text(json.dumps(dict(state_bytes=m.size,capture_240_samples=capture,poll_240_samples=poll,hardware_latency_measured=False),indent=2)+'\n')

if __name__=='__main__':
    r=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(HookTests))
    (ROOT/'call-audio/hooks-verification.json').write_text(json.dumps(dict(tests=r.testsRun,passed=r.wasSuccessful(),stock_sha256=SOURCE_SHA,
        real_stock_rx_function_emulated=True,tx_ramp_mocked=True,platform_clock_and_storage_mocked=True,device_accessed=False,firmware_image_created=False),indent=2)+'\n')
    raise SystemExit(0 if r.wasSuccessful() else 1)
