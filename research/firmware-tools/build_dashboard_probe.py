"""Build a local, data-only R640 marker; never communicates with a device."""
import json
import struct
from build_probe import (ROOT, SOURCE_NAME, SOURCE_SHA, SIZE, SEGMENT_START,
                         SEGMENT_SIZE, SANITY_DIGITS_OFFSET, BASE, sha, crc,
                         require, verify_layout_and_crcs, write_new_or_identical)

NAME_VA = 0x104beb98
NAME_OFFSET = NAME_VA - BASE + SEGMENT_START
OLD_NAME = b'Galaxy Buds4 Pro'
NEW_NAME = b'Galaxy Buds4 PrX'
OUTPUT_NAME = 'R640XXU0AZD2-dashboard-D003.OFFLINE.bin'
CRC_TABLE_VA = 0x1049ff14


def active_fota_crc(stock, payload):
    """Reproduce 0x101b90a8 using its table, including the implicit XOR convention."""
    table = struct.unpack_from('<256I', stock, CRC_TABLE_VA - BASE + 28)
    value = 0
    for byte in payload:
        value = (value >> 8) ^ table[(value ^ byte) & 255]
    return value


def build_dashboard(data):
    require(sha(data) == SOURCE_SHA, 'Requires exact original AZD2')
    verify_layout_and_crcs(data)
    require(data[NAME_OFFSET:NAME_OFFSET + 17] == OLD_NAME + b'\0', 'Wrong string context')
    # The ALL_CURRENT_STATES path loads this literal for STATE_FULL_NAME (0x223).
    require(data[0x10215c9c - BASE + 28:0x10215ca2 - BASE + 28] ==
            bytes.fromhex('954b40f22321'), 'Wrong dashboard caller')
    require(struct.unpack_from('<I', data, 0x10215ef4 - BASE + 28)[0] == NAME_VA,
            'Wrong dashboard literal pointer')
    result = bytearray(data)
    hunks = []

    def replace(offset, new, purpose):
        old = bytes(result[offset:offset + len(new)])
        result[offset:offset + len(new)] = new
        hunks.append({'offset': offset, 'offset_hex': hex(offset),
                      'old_hex': old.hex(), 'new_hex': new.hex(), 'purpose': purpose})

    replace(NAME_OFFSET + 15, b'X', 'One data byte in STATE_FULL_NAME: Pro -> PrX')
    replace(SANITY_DIGITS_OFFSET, f'{crc(result[28:SANITY_DIGITS_OFFSET]):08X}'.encode(),
            'Internal image sanity CRC')
    outer = struct.pack('<I', crc(result[28:28 + SEGMENT_SIZE]))
    replace(16, outer, 'FOTA segment CRC')
    replace(SIZE - 4, outer, 'FOTA trailer CRC')
    checks = verify_layout_and_crcs(result)
    independent = active_fota_crc(data, result[28:28 + SEGMENT_SIZE])
    require(independent == struct.unpack('<I', outer)[0], 'Active FOTA CRC disagrees')
    manifest = {
        'schema': 1, 'profile': 'dashboard-D003', 'status': 'OFFLINE_ONLY_NOT_FLASHED',
        'source_name': SOURCE_NAME, 'source_sha256': SOURCE_SHA,
        'output_name': OUTPUT_NAME, 'output_sha256': sha(result),
        'source_size': len(data), 'output_size': len(result),
        'expected_property': 547, 'expected_property_hex': '0x0223',
        'expected_property_name': 'STATE_FULL_NAME', 'expected_value': NEW_NAME.decode(),
        'baseline_live_value': OLD_NAME.decode(),
        'baseline_evidence': 'research/name-probe/name-smep-after-case-cycle.json',
        'name_va': hex(NAME_VA), 'name_file_offset': NAME_OFFSET,
        'code_instructions_changed': False, 'personal_name_write_used': False,
        'runtime_marker_observed': False, 'hunks': hunks, 'checks': checks,
        'active_fota_crc32': f'{independent:08X}',
        'changed_bytes': sum(a != b for a, b in zip(data, result)),
        'limits': [
            'A data marker would demonstrate use of modified image data, not arbitrary modified instruction execution.',
            'The displayed personal name (STATE_CURRENT_NAME/GATT) should remain unchanged.',
            'No full-system emulation, boot authentication verification or nonbooting-device recovery.',
            'Uploader allowlist has not been extended; this file is offline preparation only.'
        ]
    }
    return bytes(result), manifest


if __name__ == '__main__':
    candidate, manifest = build_dashboard((ROOT / SOURCE_NAME).read_bytes())
    dest = ROOT / 'dashboard-probe'
    write_new_or_identical(dest / OUTPUT_NAME, candidate)
    write_new_or_identical(dest / 'manifest.json', (json.dumps(manifest, indent=2) + '\n').encode())
    print(json.dumps({key: manifest[key] for key in
                     ('status', 'output_sha256', 'changed_bytes', 'expected_value', 'checks')}, indent=2))
