"""Offline checks for the data marker and the actual R640 FOTA CRC routine.

The small SMEP caller/TLV routine is emulated with only ROM memcpy stubbed.
This does not emulate the complete dashboard handler, RTOS, flash or bootloader.
"""
import json
import struct
import sys
import unittest
import zlib
from build_probe import ROOT, SOURCE_NAME, BASE, reverse, sha, SOURCE_SHA
from build_dashboard_probe import (build_dashboard, active_fota_crc, NAME_OFFSET,
                                   OLD_NAME, NEW_NAME, SANITY_DIGITS_OFFSET, SIZE)
sys.path.insert(0, str(ROOT / 'tools/pydeps'))
from unicorn import Uc, UC_ARCH_ARM, UC_MODE_THUMB, UC_MODE_MCLASS, UC_HOOK_CODE
from unicorn.arm_const import (UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_R2,
                              UC_ARM_REG_R7, UC_ARM_REG_SP, UC_ARM_REG_LR, UC_ARM_REG_PC)


def machine(image):
    uc = Uc(UC_ARCH_ARM, UC_MODE_THUMB | UC_MODE_MCLASS)
    uc.mem_map(BASE, (len(image) + 4095) & ~4095)
    uc.mem_write(BASE, image[28:-4])
    uc.mem_map(0x20000000, 0x100000)
    uc.reg_write(UC_ARM_REG_SP, 0x200f0000)
    return uc


def dashboard_tlv(image):
    uc = machine(image)
    context, output = 0x20010000, 0x20020000
    uc.mem_write(context + 0x18a, struct.pack('<H', 16))
    uc.mem_write(context + 0x1a8, struct.pack('<I', output))
    uc.mem_write(output, b'\xa7' * 64)
    uc.reg_write(UC_ARM_REG_R7, context)
    calls = []

    def code(m, address, size, user):
        if address == 0x10215caa:
            m.emu_stop()
        elif address == 0x1033d778:
            # R640 trampoline delegates memcpy to ROM @0x00100001, unavailable here.
            calls.append(address)
            dst, src, count = (m.reg_read(r) for r in
                               (UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_R2))
            assert dst == output + 3 and count == 16
            m.mem_write(dst, bytes(m.mem_read(src, count)))
            m.reg_write(UC_ARM_REG_PC, m.reg_read(UC_ARM_REG_LR))
        elif not (0x10215c96 <= address < 0x10215caa or 0x10213e2c <= address < 0x10213e68):
            raise AssertionError(f'Unexpected code: {address:x}')

    uc.hook_add(UC_HOOK_CODE, code)
    uc.emu_start(0x10215c97, 0x10215caa, count=1000)
    assert uc.reg_read(UC_ARM_REG_PC) == 0x10215caa
    assert uc.reg_read(UC_ARM_REG_SP) == 0x200f0000
    assert uc.reg_read(UC_ARM_REG_R7) == context
    assert calls == [0x1033d778]
    result = bytes(uc.mem_read(output, 64))
    assert result[19:] == b'\xa7' * 45
    assert uc.reg_read(UC_ARM_REG_R0) == 19
    return result[:19]


def emulate_crc(image, payload, initial=0):
    uc = machine(image)
    buf, state, stop = 0x20010000, 0x20020000, BASE
    uc.mem_write(buf, payload or b'\0')
    uc.mem_write(state, struct.pack('<I', initial))
    uc.reg_write(UC_ARM_REG_R0, buf)
    uc.reg_write(UC_ARM_REG_R1, len(payload))
    uc.reg_write(UC_ARM_REG_R2, state)
    uc.reg_write(UC_ARM_REG_R7, 0x1234abcd)
    uc.reg_write(UC_ARM_REG_LR, stop | 1)
    uc.emu_start(0x101b90a9, stop, count=100000)
    assert uc.reg_read(UC_ARM_REG_PC) == stop
    assert uc.reg_read(UC_ARM_REG_SP) == 0x200f0000
    assert uc.reg_read(UC_ARM_REG_R7) == 0x1234abcd
    return struct.unpack('<I', uc.mem_read(state, 4))[0]


class DashboardProbeTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.stock = (ROOT / SOURCE_NAME).read_bytes()
        cls.candidate, cls.manifest = build_dashboard(cls.stock)

    def test_only_one_data_byte_and_checksums_change(self):
        actual = {i for i, (a, b) in enumerate(zip(self.stock, self.candidate)) if a != b}
        checksums = set(range(16, 20)) | set(range(SIZE - 4, SIZE)) | set(range(SANITY_DIGITS_OFFSET, SANITY_DIGITS_OFFSET + 8))
        self.assertEqual(actual - checksums, {NAME_OFFSET + 15})
        self.assertEqual(self.stock[NAME_OFFSET:NAME_OFFSET + 17], OLD_NAME + b'\0')
        self.assertEqual(self.candidate[NAME_OFFSET:NAME_OFFSET + 17], NEW_NAME + b'\0')
        self.assertEqual(len(self.stock), len(self.candidate))

    def test_real_dashboard_caller_emits_expected_tlv(self):
        self.assertEqual(dashboard_tlv(self.stock), bytes.fromhex('230210') + OLD_NAME)
        self.assertEqual(dashboard_tlv(self.candidate), bytes.fromhex('230210') + NEW_NAME)

    def test_active_crc_arm_code_matches_zlib(self):
        for payload in (b'', b'123456789', bytes(range(256)), bytes(range(256)) * 4):
            for initial in (0, 0x12345678):
                self.assertEqual(emulate_crc(self.stock, payload, initial), zlib.crc32(payload, initial))

    def test_active_crc_table_matches_complete_images(self):
        for data in (self.stock, self.candidate):
            self.assertEqual(active_fota_crc(self.stock, data[28:-4]), struct.unpack_from('<I', data, 16)[0])

    def test_exact_local_reversal_and_unknown_source_rejection(self):
        self.assertEqual(sha(reverse(self.candidate, self.manifest)), SOURCE_SHA)
        with self.assertRaises(ValueError):
            build_dashboard(self.candidate)


if __name__ == '__main__':
    suite = unittest.defaultTestLoader.loadTestsFromTestCase(DashboardProbeTests)
    run = unittest.TextTestRunner(verbosity=2).run(suite)
    report = {
        'tests_run': run.testsRun, 'passed': run.wasSuccessful(),
        'source_sha256': SOURCE_SHA, 'candidate_sha256': DashboardProbeTests.manifest['output_sha256'],
        'stock_dashboard_tlv_hex': dashboard_tlv(DashboardProbeTests.stock).hex(),
        'candidate_dashboard_tlv_hex': dashboard_tlv(DashboardProbeTests.candidate).hex(),
        'crc_function': '0x101b90a8', 'crc_table': '0x1049ff14',
        'caller': '0x1031ee58 TwaFotaFlash_CheckImgCrc',
        'crc_check': 'Original ARM routine agrees with zlib for eight empty/short/chunk-sized and seeded cases; extracted table agrees for both complete segments.',
        'limits': 'Offline bounded emulation; dashboard ROM memcpy stubbed. No flash, RTOS, bootloader, radio or recovery emulated.',
        'device_accessed': False
    }
    dest = ROOT / 'dashboard-probe'
    dest.mkdir(exist_ok=True)
    (dest / 'verification.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    raise SystemExit(0 if run.wasSuccessful() else 1)
