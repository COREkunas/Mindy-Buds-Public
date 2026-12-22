"""R007 bounded emulation against real original caller and TLV constructor."""
import json
import struct
import unittest
from build_probe import ROOT,SOURCE_NAME,SOURCE_SHA,BASE,SIZE,SANITY_DIGITS_OFFSET,sha,reverse
from build_sco_buffer_probe import build,READS,block
from test_le_state_probe import emulate,active_fota_crc,Cs,CS_ARCH_ARM,CS_MODE_THUMB,CS_MODE_MCLASS

class ScoBufferTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.stock=(ROOT/SOURCE_NAME).read_bytes();cls.image,cls.manifest=build(cls.stock)
    def test_instructions(self):
        md=Cs(CS_ARCH_ARM,CS_MODE_THUMB|CS_MODE_MCLASS)
        for row in READS:
            ins=list(md.disasm(block(row),row['va']))
            self.assertEqual(sum(i.size for i in ins),16)
            self.assertEqual([i.mnemonic for i in ins],['mov','movs','movw','movt','movw'])
            self.assertEqual(ins[-1].op_str,f"r1, #{row['tag']:#x}")
    def test_read_only_descriptors_capacity_and_registers(self):
        original=b''.join(struct.pack('<HB',tag,len(s))+s for tag,s in [(0x218,b'SM-R640'),(0x222,b'Buds4 Pro'),(0x223,b'Galaxy Buds4 Pro')])
        self.assertEqual(emulate(self.stock,bytes(96),modified=False,reads=READS,config_base=0x200a8380),original)
        for config in [bytes(96),bytes(range(96)),bytes([255])*96]:
            expected=b''.join(struct.pack('<HB',r['tag'],r['length'])+config[r['address']-0x200a8380:r['address']-0x200a8380+r['length']] for r in READS)
            for previous,offset in [(13,0),(3,1),(255,7)]:
                self.assertEqual(emulate(self.image,config,previous,offset,reads=READS,config_base=0x200a8380),expected)
                self.assertEqual(len(expected),41)
    def test_exact_edits_and_reversal(self):
        allowed=set(range(16,20))|set(range(SIZE-4,SIZE))|set(range(SANITY_DIGITS_OFFSET,SANITY_DIGITS_OFFSET+8))
        for row in READS:
            off=row['va']-BASE+28;allowed.update(range(off,off+16))
        self.assertLessEqual({i for i,(a,b) in enumerate(zip(self.stock,self.image)) if a!=b},allowed)
        self.assertEqual(sha(reverse(self.image,self.manifest)),SOURCE_SHA)
        with self.assertRaises(ValueError):build(self.image)
    def test_active_crc(self):
        self.assertEqual(active_fota_crc(self.stock,self.image[28:-4]),struct.unpack_from('<I',self.image,16)[0])

if __name__=='__main__':
    result=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(ScoBufferTests))
    report={'tests':result.testsRun,'successful':result.wasSuccessful(),'candidate_sha256':ScoBufferTests.manifest['output_sha256'],
        'emulated_cases':10,'original_tlv_capacity_bytes':41,'modified_tlv_capacity_bytes':41,'state_page_read_only':True,
        'rom_memcpy_stubbed':True,'whole_boot_emulated':False,'device_accessed':False}
    (ROOT/'sco-buffer-probe/verification.json').write_text(json.dumps(report,indent=2)+'\n')
    raise SystemExit(0 if result.wasSuccessful() else 1)
