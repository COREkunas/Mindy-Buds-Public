"""R005 fixed-read proof: original predecessor/TLV/successor, no hardware."""
import json
import struct
import sys
import unittest
from build_probe import ROOT, SOURCE_NAME, BASE, SOURCE_SHA, SIZE, SANITY_DIGITS_OFFSET, reverse, sha
from build_audio_state_probe import build_audio_state, VA, OFFSET, OLD, NEW, STATE, STATE_SIZE, TAG
from test_dashboard_probe import machine, active_fota_crc
sys.path.insert(0, str(ROOT / 'tools/pydeps'))
from capstone import Cs, CS_ARCH_ARM, CS_MODE_THUMB, CS_MODE_MCLASS
from unicorn import UC_HOOK_CODE, UC_HOOK_MEM_WRITE, UC_PROT_READ
from unicorn.arm_const import *


def exercise(image, state, previous_length=13, output_offset=0):
    assert len(state) == STATE_SIZE
    uc = machine(image)
    context, output = 0x20010000, 0x20020040 + output_offset
    initial = output - previous_length
    uc.mem_write(context + 0x18a, struct.pack('<H', 16))
    uc.mem_write(context + 0x1a8, struct.pack('<I', initial))
    uc.mem_write(output - 32, b'\xa7' * 96)
    uc.mem_write(STATE-4, b'\x59'*4 + state + b'\x93'*4)
    uc.mem_protect(STATE & ~0xfff, 4096, UC_PROT_READ)
    preserved = [UC_ARM_REG_R4, UC_ARM_REG_R5, UC_ARM_REG_R6, UC_ARM_REG_R8,
                 UC_ARM_REG_R9, UC_ARM_REG_R10, UC_ARM_REG_R11]
    for i, reg in enumerate(preserved): uc.reg_write(reg, 0xa5a51000+i)
    uc.reg_write(UC_ARM_REG_R7, context)
    uc.reg_write(UC_ARM_REG_R0, previous_length)
    uc.reg_write(UC_ARM_REG_R3, 0xdeadbeef)  # Original predecessor must calculate the output pointer.
    calls, writes = [], []

    def code(m, address, size, user):
        if address == 0x10215cb8:
            m.emu_stop()
        elif address == 0x1033d778:
            dst, src, count = (m.reg_read(r) for r in (UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_R2))
            assert dst == output + 3 and src == STATE and count == STATE_SIZE
            calls.append((dst, src, count))
            m.mem_write(dst, bytes(m.mem_read(src, count)))
            m.reg_write(UC_ARM_REG_PC, m.reg_read(UC_ARM_REG_LR))
        elif not (0x10215c88 <= address < 0x10215cb8 or 0x10213e2c <= address < 0x10213e68):
            raise AssertionError(f'Unexpected code {address:x}')

    def write(m, access, address, size, value, user):
        assert (output <= address and address+size <= output+19 or
                context+0x1a8 <= address and address+size <= context+0x1ac or
                0x200eff80 <= address and address+size <= 0x200f0000), hex(address)
        writes.append((address, size))

    uc.hook_add(UC_HOOK_CODE, code)
    uc.hook_add(UC_HOOK_MEM_WRITE, write)
    uc.emu_start(0x10215c89, 0x10215cb8, count=1000)
    assert uc.reg_read(UC_ARM_REG_PC) == 0x10215cb8
    assert uc.reg_read(UC_ARM_REG_SP) == 0x200f0000
    assert uc.reg_read(UC_ARM_REG_R7) == context
    for i, reg in enumerate(preserved): assert uc.reg_read(reg) == 0xa5a51000+i
    assert uc.reg_read(UC_ARM_REG_R0) == 19
    assert struct.unpack('<I', uc.mem_read(context+0x1a8,4))[0] == output+19
    assert len(calls) == 1 and writes
    assert bytes(uc.mem_read(STATE-4,24)) == b'\x59'*4 + state + b'\x93'*4
    assert bytes(uc.mem_read(output-32,32)) == b'\xa7'*32
    assert bytes(uc.mem_read(output+19,45)) == b'\xa7'*45
    return bytes(uc.mem_read(output,19))


class AudioStateTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.stock = (ROOT / SOURCE_NAME).read_bytes()
        cls.image, cls.manifest = build_audio_state(cls.stock)

    def test_exact_encodings(self):
        md = Cs(CS_ARCH_ARM, CS_MODE_THUMB | CS_MODE_MCLASS)
        actual = [(i.mnemonic, i.op_str, i.size) for i in md.disasm(NEW, VA)]
        self.assertEqual(actual, [('mov','r0, r3',2), ('movs','r2, #0x10',2),
                                 ('movw','r3, #0x5498',4), ('movt','r3, #0x2005',4),
                                 ('movw','r1, #0x7f24',4)])

    def test_original_predecessor_and_successor_with_fixed_read(self):
        states = [bytes(16), bytes(range(16)), bytes([255])*16,
                  struct.pack('<IIII', 0x20081200, 1, 16000, 0x20085000)]
        for state in states:
            for previous_length, offset in [(13,0),(3,1),(255,7)]:
                with self.subTest(state=state.hex(), previous_length=previous_length, offset=offset):
                    self.assertEqual(exercise(self.image,state,previous_length,offset), struct.pack('<HB',TAG,16)+state)

    def test_only_fixed_slice_and_checksums_changed(self):
        actual = {i for i,(a,b) in enumerate(zip(self.stock,self.image)) if a != b}
        permitted = set(range(OFFSET,OFFSET+16)) | set(range(16,20)) | set(range(SIZE-4,SIZE)) | set(range(SANITY_DIGITS_OFFSET,SANITY_DIGITS_OFFSET+8))
        self.assertLessEqual(actual, permitted)
        self.assertEqual(len(self.image),len(self.stock))
        self.assertEqual(self.image[OFFSET+16:OFFSET+20], self.stock[OFFSET+16:OFFSET+20])

    def test_active_crc_and_exact_reversal(self):
        self.assertEqual(active_fota_crc(self.stock,self.image[28:-4]),struct.unpack_from('<I',self.image,16)[0])
        self.assertEqual(sha(reverse(self.image,self.manifest)),SOURCE_SHA)
        with self.assertRaises(ValueError): build_audio_state(self.image)


if __name__ == '__main__':
    result = unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(AudioStateTests))
    report = {'tests':result.testsRun, 'successful':result.wasSuccessful(),
              'candidate_sha256':AudioStateTests.manifest['output_sha256'],
              'runtime_test_cases':12, 'source_state_page_read_only_in_emulator':True,
              'original_predecessor_tlv_successor_executed':True,
              'rom_memcpy_stubbed':True, 'whole_boot_emulated':False,
              'device_accessed':False, 'audio_export_implemented':False}
    dest = ROOT/'audio-state-probe';dest.mkdir(exist_ok=True)
    (dest/'verification.json').write_text(json.dumps(report,indent=2)+'\n')
    raise SystemExit(0 if result.wasSuccessful() else 1)
