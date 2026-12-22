"""Bounded ARM emulation of the real name getter and its default-name routine.

External OS/storage/library calls are stubbed; this is not full-device emulation.
"""
import json
import struct
import sys
import unittest
from build_probe import ROOT, SOURCE_NAME, BASE, reverse, verify_layout_and_crcs
from build_name_probe import build_name, NAME, OUTPUT_NAME, PATCH1_VA, PATCH2_VA
sys.path.insert(0,str(ROOT/'tools/pydeps'))
from capstone import Cs,CS_ARCH_ARM,CS_MODE_THUMB,CS_MODE_MCLASS
from unicorn import Uc,UC_ARCH_ARM,UC_MODE_THUMB,UC_MODE_MCLASS,UC_HOOK_CODE,UC_HOOK_MEM_WRITE
from unicorn.arm_const import (UC_ARM_REG_R0,UC_ARM_REG_R1,UC_ARM_REG_R2,UC_ARM_REG_R3,
 UC_ARM_REG_R4,UC_ARM_REG_R5,UC_ARM_REG_R6,UC_ARM_REG_R7,UC_ARM_REG_R8,UC_ARM_REG_R9,
 UC_ARM_REG_R10,UC_ARM_REG_R11,UC_ARM_REG_SP,UC_ARM_REG_LR,UC_ARM_REG_PC)


def emulate(image, lost=False, null_length=False, null_buffer=False):
    uc=Uc(UC_ARCH_ARM,UC_MODE_THUMB|UC_MODE_MCLASS)
    segment=image[28:-4]
    uc.mem_map(BASE,(len(segment)+4095)&~4095)
    uc.mem_write(BASE,segment)
    uc.mem_map(0x20000000,0x100000)
    stop=0x10010000;uc.mem_map(stop,4096);uc.mem_write(stop,b'\x00\xbf')
    nv=0x20010000;buf=0x20090000;length=0x20091000;stack=0x200f0000
    old=b"Demo's Buds4 Pro";lost_name=b'Buds4 Pro (LOST)'
    uc.mem_write(nv+0x215,bytes([len(old)]));uc.mem_write(nv+0x216,old+b'\0')
    uc.mem_write(nv+0x405,bytes([int(lost)]));uc.mem_write(nv+0x406,bytes([len(lost_name)]))
    uc.mem_write(nv+0x407,lost_name+b'\0')
    nv_before=bytes(uc.mem_read(nv,0x500))
    uc.mem_write(buf,b'\xa7'*64);uc.mem_write(length,b'\x00')
    uc.mem_write(0x20000d14,struct.pack('<I',0x59268317))
    saved=[UC_ARM_REG_R4,UC_ARM_REG_R5,UC_ARM_REG_R6,UC_ARM_REG_R7,
           UC_ARM_REG_R8,UC_ARM_REG_R9,UC_ARM_REG_R10,UC_ARM_REG_R11]
    for i,r in enumerate(saved):uc.reg_write(r,0x55550000+i)
    uc.reg_write(UC_ARM_REG_R0,0 if null_length else length)
    uc.reg_write(UC_ARM_REG_R1,0 if null_buffer else buf)
    uc.reg_write(UC_ARM_REG_SP,stack);uc.reg_write(UC_ARM_REG_LR,stop|1)
    calls=[];writes=[]
    def code(machine,address,size,user):
        if address==stop:machine.emu_stop();return
        if 0x10319df8<=address<0x10319ff4 or 0x10319d0c<=address<0x10319dbc:return
        calls.append(hex(address))
        r0=machine.reg_read(UC_ARM_REG_R0);r1=machine.reg_read(UC_ARM_REG_R1)
        if address==0x10320080:result=nv
        elif address in (0x10322758,0x1032011c,0x1032008c,0x10320090,0x101cb668):result=0
        elif address in (0x1031ca5c,0x1031ca7c):machine.mem_write(r0,b'\x11\x22\x33\x44\x55\x66');result=r0
        elif address==0x101b77fc:result=0 if machine.mem_read(r0,6)==machine.mem_read(r1,6) else 1
        elif address==0x103389d0:result=len(bytes(machine.mem_read(r0,128)).split(b'\0')[0])
        elif address==0x101c9a28:result=0x20080000
        else:raise AssertionError(f'Unexpected external call {address:08x}')
        machine.reg_write(UC_ARM_REG_R0,result)
        machine.reg_write(UC_ARM_REG_PC,machine.reg_read(UC_ARM_REG_LR))
    def write(machine,access,address,size,value,user):
        writes.append((address,size))
        if not (stack-0x2000<=address<stack or buf<=address and address+size<=buf+51 or address==length and size==1):
            raise AssertionError(f'Unexpected memory write {address:x}+{size}')
    uc.hook_add(UC_HOOK_CODE,code)
    uc.hook_add(UC_HOOK_MEM_WRITE,write)
    uc.emu_start(0x10319df9,stop,count=5000)
    if uc.reg_read(UC_ARM_REG_PC)!=stop:raise AssertionError('Function failed to return within instruction bound')
    if uc.reg_read(UC_ARM_REG_SP)!=stack:raise AssertionError('Unbalanced stack')
    for i,r in enumerate(saved):
        if uc.reg_read(r)!=0x55550000+i:raise AssertionError('Callee-saved register changed')
    if bytes(uc.mem_read(nv,0x500))!=nv_before:raise AssertionError('Persistent name/config changed')
    out=bytes(uc.mem_read(buf,64));n=uc.mem_read(length,1)[0]
    return {'return':uc.reg_read(UC_ARM_REG_R0),'length':n,'name':out[:n].decode(),
            'buffer_hex':out.hex(),'external_calls':calls,'writes':len(writes)}


class NameProbeTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.stock=(ROOT/SOURCE_NAME).read_bytes()
        cls.patched,cls.manifest=build_name(cls.stock)

    def test_normal_name_changes_only_in_patched_code(self):
        old=emulate(self.stock);new=emulate(self.patched)
        self.assertEqual(old['name'],"Demo's Buds4 Pro")
        self.assertEqual(new['name'],NAME.decode())
        self.assertEqual(new['return'],0)
        self.assertEqual(new['length'],16)
        self.assertNotIn('0x10320090',new['external_calls'])
        self.assertEqual(bytes.fromhex(new['buffer_hex'])[17:],b'\xa7'*47)

    def test_lost_mode_is_unchanged(self):
        self.assertEqual(emulate(self.stock,lost=True),emulate(self.patched,lost=True))
        self.assertEqual(emulate(self.patched,lost=True)['name'],'Buds4 Pro (LOST)')

    def test_null_parameters_keep_original_error_handling(self):
        for kwargs in ({'null_length':True},{'null_buffer':True}):
            self.assertEqual(emulate(self.stock,**kwargs),emulate(self.patched,**kwargs))

    def test_crc_scope_and_file_reversal(self):
        verify_layout_and_crcs(self.patched)
        self.assertEqual(reverse(self.patched,self.manifest),self.stock)
        allowed={i for h in self.manifest['hunks'] for i in range(h['offset'],h['offset']+len(bytes.fromhex(h['old_hex'])))}
        actual={i for i,(a,b) in enumerate(zip(self.stock,self.patched)) if a!=b}
        self.assertTrue(actual<=allowed)
        self.assertEqual(len(actual),40)

    def test_branch_targets_and_immutable_build(self):
        md=Cs(CS_ARCH_ARM,CS_MODE_THUMB|CS_MODE_MCLASS)
        for start,target in ((PATCH1_VA,0x10319e82),(PATCH2_VA,0x10319f92)):
            off=start-BASE+28
            asm=list(md.disasm_lite(self.patched[off:off+4],start))
            self.assertEqual([(i[2],i[3]) for i in asm],[('b',f'#{target:#x}'),('nop','')])
        self.assertEqual(self.patched,(ROOT/'name-probe'/OUTPUT_NAME).read_bytes())
        with self.assertRaises(ValueError):build_name(self.patched)


if __name__=='__main__':
    result=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(NameProbeTests))
    report={'tests':result.testsRun,'passed':result.wasSuccessful(),'failures':len(result.failures),'errors':len(result.errors),
      'emulated_scope':'Real Thumb name getter and default-name constructor, external OS/NVRAM/library calls stubbed',
      'full_device_emulation':False,'device_access':False}
    if result.wasSuccessful():
        report['stock_normal']=emulate(NameProbeTests.stock)
        report['patched_normal']=emulate(NameProbeTests.patched)
    (ROOT/'name-probe/verification.json').write_text(json.dumps(report,indent=2)+'\n')
    sys.exit(0 if result.wasSuccessful() else 1)
