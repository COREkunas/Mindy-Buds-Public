"""Bounded offline I004 proof. No device access or upload."""
import json
import struct
import sys
import unittest
from build_probe import ROOT, SOURCE_NAME, BASE, SOURCE_SHA, SIZE, SANITY_DIGITS_OFFSET, reverse, sha
from build_instruction_probe import build_instruction, VA, OFFSET, OLD, NEW
from test_dashboard_probe import dashboard_tlv, active_fota_crc
sys.path.insert(0, str(ROOT / 'tools/pydeps'))
from capstone import Cs, CS_ARCH_ARM, CS_MODE_THUMB, CS_MODE_MCLASS


class InstructionProbeTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.stock = (ROOT / SOURCE_NAME).read_bytes()
        cls.image, cls.manifest = build_instruction(cls.stock)

    def test_instruction_encoding_preserves_size_and_destination(self):
        md = Cs(CS_ARCH_ARM, CS_MODE_THUMB | CS_MODE_MCLASS)
        before = list(md.disasm(OLD, VA)); after = list(md.disasm(NEW, VA))
        self.assertEqual([(i.mnemonic,i.op_str,i.size) for i in before], [('movw','r1, #0x223',4)])
        self.assertEqual([(i.mnemonic,i.op_str,i.size) for i in after], [('movw','r1, #0x7f23',4)])

    def test_real_caller_and_tlv_builder_emit_new_tag_only(self):
        original = dashboard_tlv(self.stock); modified = dashboard_tlv(self.image)
        self.assertEqual(original, b'\x23\x02\x10Galaxy Buds4 Pro')
        self.assertEqual(modified, b'\x23\x7f\x10Galaxy Buds4 Pro')
        self.assertEqual(original[2:], modified[2:])

    def test_only_one_instruction_and_three_checksums_changed(self):
        changes = {i for i,(a,b) in enumerate(zip(self.stock,self.image)) if a != b}
        checksums = set(range(16,20)) | set(range(SIZE-4,SIZE)) | set(range(SANITY_DIGITS_OFFSET,SANITY_DIGITS_OFFSET+8))
        self.assertEqual(changes-checksums, {OFFSET,OFFSET+1,OFFSET+3})
        self.assertEqual(len(self.stock),len(self.image))

    def test_active_fota_crc_accepts_consistent_container(self):
        self.assertEqual(active_fota_crc(self.stock,self.image[28:-4]),struct.unpack_from('<I',self.image,16)[0])

    def test_exact_reversal_and_unknown_image_rejection(self):
        self.assertEqual(sha(reverse(self.image,self.manifest)),SOURCE_SHA)
        with self.assertRaises(ValueError): build_instruction(self.image)


if __name__ == '__main__':
    result = unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(InstructionProbeTests))
    proof = {'kind':'bounded_offline_emulation','tests':result.testsRun,'successful':result.wasSuccessful(),
             'rom_memcpy_stubbed':True,'whole_boot_emulated':False,'device_execution_verified':False,
             'candidate_sha256':InstructionProbeTests.manifest['output_sha256']}
    dest = ROOT / 'instruction-probe'; dest.mkdir(exist_ok=True)
    (dest/'verification.json').write_text(json.dumps(proof,indent=2)+'\n')
    raise SystemExit(0 if result.wasSuccessful() else 1)
