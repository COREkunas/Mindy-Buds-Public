"""R006 bounded original-caller/TLV emulation; no hardware access."""
import json
import struct
import sys
import unittest
from build_probe import ROOT,SOURCE_NAME,SOURCE_SHA,BASE,SIZE,SANITY_DIGITS_OFFSET,sha,reverse
from build_le_state_probe import build,READS,block
from test_dashboard_probe import machine,active_fota_crc
sys.path.insert(0,str(ROOT/'tools/pydeps'))
from unicorn import UC_HOOK_CODE,UC_HOOK_MEM_WRITE,UC_PROT_READ
from unicorn.arm_const import *
from capstone import Cs,CS_ARCH_ARM,CS_MODE_THUMB,CS_MODE_MCLASS


def emulate(image,config,previous=13,offset=0,modified=True,reads=None,config_base=0x200723c0):
    reads=READS if reads is None else reads
    uc=machine(image);context=0x20010000;output=0x20020040+offset
    uc.mem_write(config_base,config);uc.mem_protect(config_base&~4095,4096,UC_PROT_READ)
    uc.mem_write(context+0x18a,struct.pack('<HHH',16,9,7))
    uc.mem_write(context+0x1a8,struct.pack('<I',output-previous))
    uc.mem_write(output-32,b'\xa7'*128)
    uc.reg_write(UC_ARM_REG_R7,context);uc.reg_write(UC_ARM_REG_R0,previous)
    calls=[];regs=[UC_ARM_REG_R4,UC_ARM_REG_R5,UC_ARM_REG_R6,UC_ARM_REG_R8,UC_ARM_REG_R9,UC_ARM_REG_R10,UC_ARM_REG_R11]
    for i,reg in enumerate(regs):uc.reg_write(reg,0xa5a51000+i)
    def code(m,address,size,user):
        if address==0x1033d778:
            dst,src,length=(m.reg_read(r) for r in [UC_ARM_REG_R0,UC_ARM_REG_R1,UC_ARM_REG_R2])
            i=len(calls);row=reads[i];expected_src=row['address'] if modified else [0x104beb84,0x104beb8c,0x104beb98][i]
            assert length==row['length'] and src==expected_src
            assert dst==output+sum(r['length']+3 for r in reads[:i])+3
            m.mem_write(dst,bytes(m.mem_read(src,length)));calls.append((src,length));m.reg_write(UC_ARM_REG_PC,m.reg_read(UC_ARM_REG_LR))
        elif not (0x10215c44<=address<0x10215cb8 or 0x10213e2c<=address<0x10213e68):
            raise AssertionError(hex(address))
    def write(m,access,address,size,value,user):
        assert (output<=address and address+size<=output+41 or context+0x1a8<=address and address+size<=context+0x1ac or 0x200eff80<=address and address+size<=0x200f0000),hex(address)
    uc.hook_add(UC_HOOK_CODE,code);uc.hook_add(UC_HOOK_MEM_WRITE,write)
    uc.emu_start(0x10215c45,0x10215cb8,count=2000)
    assert len(calls)==3 and uc.reg_read(UC_ARM_REG_PC)==0x10215cb8
    assert uc.reg_read(UC_ARM_REG_SP)==0x200f0000 and uc.reg_read(UC_ARM_REG_R7)==context
    for i,reg in enumerate(regs):assert uc.reg_read(reg)==0xa5a51000+i
    assert struct.unpack('<I',uc.mem_read(context+0x1a8,4))[0]==output+41
    assert bytes(uc.mem_read(output-32,32))==b'\xa7'*32
    assert bytes(uc.mem_read(output+41,55))==b'\xa7'*55
    assert bytes(uc.mem_read(config_base,len(config)))==config
    return bytes(uc.mem_read(output,41))


class LeStateTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.stock=(ROOT/SOURCE_NAME).read_bytes();cls.image,cls.manifest=build(cls.stock)

    def test_exact_three_instruction_blocks(self):
        md=Cs(CS_ARCH_ARM,CS_MODE_THUMB|CS_MODE_MCLASS)
        for row in READS:
            ins=list(md.disasm(block(row),row['va']))
            self.assertEqual(sum(i.size for i in ins),16)
            self.assertEqual([i.mnemonic for i in ins],['mov','movs','movw','movt','movw'])
            self.assertEqual(ins[0].op_str,'r0, r3')
            self.assertEqual(ins[-1].op_str,f"r1, #{row['tag']:#x}")

    def test_original_capacity_and_full_tlv_chain(self):
        original=b''.join(struct.pack('<HB',tag,len(s))+s for tag,s in [(0x218,b'SM-R640'),(0x222,b'Buds4 Pro'),(0x223,b'Galaxy Buds4 Pro')])
        self.assertEqual(emulate(self.stock,bytes(36),modified=False),original)
        for config in [bytes(36),bytes(range(36)),bytes([255])*36]:
            expected=b''.join(struct.pack('<HB',r['tag'],r['length'])+config[r['address']-0x200723c0:r['address']-0x200723c0+r['length']] for r in READS)
            for previous,offset in [(13,0),(3,1),(255,7)]:
                self.assertEqual(emulate(self.image,config,previous,offset),expected)
                self.assertEqual(len(expected),len(original))

    def test_bounded_edits_and_reversal(self):
        allowed=set(range(16,20))|set(range(SIZE-4,SIZE))|set(range(SANITY_DIGITS_OFFSET,SANITY_DIGITS_OFFSET+8))
        for row in READS:
            off=row['va']-BASE+28;allowed.update(range(off,off+16))
        changes={i for i,(a,b) in enumerate(zip(self.stock,self.image)) if a!=b}
        self.assertLessEqual(changes,allowed);self.assertEqual(len(self.image),len(self.stock))
        self.assertEqual(sha(reverse(self.image,self.manifest)),SOURCE_SHA)
        with self.assertRaises(ValueError):build(self.image)

    def test_active_crc_table(self):
        self.assertEqual(active_fota_crc(self.stock,self.image[28:-4]),struct.unpack_from('<I',self.image,16)[0])


if __name__=='__main__':
    result=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(LeStateTests))
    report={'tests':result.testsRun,'successful':result.wasSuccessful(),'candidate_sha256':LeStateTests.manifest['output_sha256'],
            'emulated_cases':10,'original_tlv_capacity_bytes':41,'modified_tlv_capacity_bytes':41,
            'state_page_read_only':True,'rom_memcpy_stubbed':True,'whole_boot_emulated':False,'device_accessed':False}
    (ROOT/'le-state-probe/verification.json').write_text(json.dumps(report,indent=2)+'\n')
    raise SystemExit(0 if result.wasSuccessful() else 1)
