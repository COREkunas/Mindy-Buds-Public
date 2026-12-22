"""Offline integrity, exact-scope and reversibility checks. Never accesses earbuds."""
import copy
import json
import struct
import sys
import unittest
from build_probe import (ROOT, BASE, CODE_OFFSET, STRING_OFFSET, SANITY_DIGITS_OFFSET,
    SEGMENT_START, SEGMENT_SIZE, SIZE, SOURCE_SHA, SOURCE_NAME, OUTPUT_NAME,
    build, reverse, verify_layout_and_crcs, crc, sha)

sys.path.insert(0, str(ROOT / 'tools' / 'pydeps'))
from capstone import Cs, CS_ARCH_ARM, CS_MODE_THUMB, CS_MODE_MCLASS


class OfflineProbeTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.original = (ROOT / SOURCE_NAME).read_bytes()
        cls.candidate, cls.manifest = build(cls.original)

    def test_original_integrity_and_independent_firmware_crc_table(self):
        result = verify_layout_and_crcs(self.original)
        self.assertEqual(result['segment_crc32'], '8BE8497F')
        self.assertEqual(result['internal_crc32'], 'C89145AF')
        # Table address recovered from the firmware's own CRC routine at VA 0x1018e4b8.
        table = struct.unpack_from('<256I', self.original, 0x103f7f0c-BASE+SEGMENT_START)
        self.assertEqual(table[:4], (0, 0x77073096, 0xee0e612c, 0x990951ba))
        def from_target_table(data):
            value = 0xffffffff
            for byte in data:
                value = table[(value ^ byte) & 255] ^ (value >> 8)
            return value ^ 0xffffffff
        self.assertEqual(from_target_table(self.original[SEGMENT_START:SANITY_DIGITS_OFFSET]),
                         0xc89145af)
        self.assertEqual(from_target_table(self.candidate[SEGMENT_START:SEGMENT_START+SEGMENT_SIZE]),
                         int(self.manifest['checks']['segment_crc32'],16))

    def test_exact_patch_scope_and_deterministic_output(self):
        candidate, manifest = build(self.original)
        self.assertEqual(candidate, self.candidate)
        self.assertEqual(manifest, self.manifest)
        self.assertEqual(len(candidate), SIZE)
        allowed = set()
        for offset, length in ((CODE_OFFSET,2), (STRING_OFFSET,8), (SANITY_DIGITS_OFFSET,8), (16,4), (SIZE-4,4)):
            allowed.update(range(offset, offset+length))
        changes = {i for i,(x,y) in enumerate(zip(self.original,candidate)) if x != y}
        self.assertTrue(changes <= allowed)
        self.assertEqual(len(changes), 23)
        self.assertFalse(manifest['device_execution_verified'])

    def test_thumb_instruction_and_log_call_context(self):
        md = Cs(CS_ARCH_ARM, CS_MODE_THUMB | CS_MODE_MCLASS)
        before = list(md.disasm_lite(self.original[CODE_OFFSET:CODE_OFFSET+12],0x100a336a))
        after = list(md.disasm_lite(self.candidate[CODE_OFFSET:CODE_OFFSET+12],0x100a336a))
        self.assertEqual(before[0],(0x100a336a,2,'ldr','r2, [sp, #0xc]'))
        self.assertEqual(after[0],(0x100a336a,2,'movs','r2, #0xa5'))
        self.assertEqual(before[1:],after[1:])
        self.assertEqual([(op,arg) for _,_,op,arg in after[1:]], [
            ('mov','r3, r0'), ('ldr','r1, [pc, #0x168]'), ('movs','r0, #0x43'),
            ('bl','#0x10055718')])
        # The literal loads the exact format-string location that was patched.
        self.assertEqual(struct.unpack_from('<I',self.original,0x100a34d8-BASE+28)[0],
                         BASE+STRING_OFFSET-28)
        label = b'LABPROBE: HW %d SW:%x \n\0'
        self.assertEqual(self.candidate[STRING_OFFSET:STRING_OFFSET+len(label)],label)
        # Real boot-mode value is subsequently reloaded, not replaced in storage.
        self.assertEqual(self.candidate[0x100a337e-BASE+28:0x100a3380-BASE+28],bytes.fromhex('039a'))

    def test_roundtrip_and_tampered_manifest_rejected(self):
        restored = reverse(self.candidate,self.manifest)
        self.assertEqual(restored,self.original)
        self.assertEqual(sha(restored),SOURCE_SHA)
        changed = copy.deepcopy(self.manifest)
        changed['hunks'][0]['old_hex'] = '0000'
        with self.assertRaises(ValueError):
            reverse(self.candidate,changed)

    def test_unknown_or_truncated_sources_rejected(self):
        for altered in (self.original[:-1], self.candidate,
                        self.original[:100]+bytes([self.original[100]^1])+self.original[101:]):
            with self.assertRaises(ValueError):
                build(altered)

    def test_internal_corruption_detected_even_with_valid_external_crcs(self):
        damaged = bytearray(self.candidate)
        damaged[CODE_OFFSET] ^= 1
        external = crc(damaged[SEGMENT_START:SEGMENT_START+SEGMENT_SIZE])
        struct.pack_into('<I',damaged,16,external)
        struct.pack_into('<I',damaged,SIZE-4,external)
        with self.assertRaisesRegex(ValueError,'Internal image CRC mismatch'):
            verify_layout_and_crcs(damaged)

    def test_trailer_corruption_and_wrong_reverse_candidate_rejected(self):
        damaged = self.candidate[:-1]+bytes([self.candidate[-1]^1])
        with self.assertRaisesRegex(ValueError,'Trailer CRC mismatch'):
            verify_layout_and_crcs(damaged)
        with self.assertRaises(ValueError):
            reverse(damaged,self.manifest)


if __name__ == '__main__':
    suite = unittest.defaultTestLoader.loadTestsFromTestCase(OfflineProbeTests)
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    report = {'tests_run':result.testsRun,'failures':len(result.failures),'errors':len(result.errors),
        'passed':result.wasSuccessful(),'device_access':False,'execution_on_hardware_verified':False,
        'emulation_performed':False,
        'scope':'Static Thumb decoding, exact patch scope, independent CRC table, negative cases and file roundtrip'}
    (ROOT/'offline-probe'/'verification.json').write_text(json.dumps(report,indent=2)+'\n',encoding='utf-8')
    sys.exit(0 if result.wasSuccessful() else 1)
