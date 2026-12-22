"""I004: one request-triggered Thumb MOVW immediate; offline only."""
import json
import struct
from build_probe import (ROOT, SOURCE_NAME, SOURCE_SHA, SIZE, SEGMENT_START,
                         SEGMENT_SIZE, SANITY_DIGITS_OFFSET, BASE, sha, crc,
                         require, verify_layout_and_crcs, write_new_or_identical)

VA = 0x10215c9e
OFFSET = VA - BASE + SEGMENT_START
OLD = bytes.fromhex('40f22321')  # movw r1, #0x0223 (STATE_FULL_NAME)
NEW = bytes.fromhex('47f62371')  # movw r1, #0x7f23 (research-only response tag)
OUTPUT = 'R640XXU0AZD2-instruction-I004.OFFLINE.bin'


def build_instruction(data):
    require(sha(data) == SOURCE_SHA, 'Requires exact original AZD2')
    verify_layout_and_crcs(data)
    require(data[OFFSET:OFFSET+4] == OLD, 'Wrong original instruction')
    require(data[OFFSET-2:OFFSET] == bytes.fromhex('954b'), 'Wrong literal load context')
    result = bytearray(data)
    hunks = []

    def replace(offset, value, reason):
        old = bytes(result[offset:offset+len(value)])
        result[offset:offset+len(value)] = value
        hunks.append({'offset': offset, 'offset_hex': hex(offset), 'old_hex': old.hex(),
                      'new_hex': value.hex(), 'purpose': reason})

    replace(OFFSET, NEW, 'Change only ALL_CURRENT_STATES full-name output tag to 0x7f23')
    replace(SANITY_DIGITS_OFFSET, f'{crc(result[28:SANITY_DIGITS_OFFSET]):08X}'.encode(), 'Internal image CRC')
    outer = struct.pack('<I', crc(result[28:28+SEGMENT_SIZE]))
    replace(16, outer, 'FOTA segment CRC')
    replace(SIZE-4, outer, 'FOTA trailer CRC')
    manifest = {
        'schema': 1, 'profile': 'instruction-I004', 'status': 'OFFLINE_ONLY_NOT_FLASHED',
        'source_name': SOURCE_NAME, 'source_sha256': SOURCE_SHA,
        'output_name': OUTPUT, 'output_sha256': sha(result),
        'source_size': len(data), 'output_size': len(result),
        'instruction_va': hex(VA), 'instruction_file_offset': OFFSET,
        'before': 'movw r1, #0x223', 'after': 'movw r1, #0x7f23',
        'hunks': hunks, 'changed_bytes': sum(a != b for a,b in zip(data,result)),
        'checks': verify_layout_and_crcs(result),
        'expected_response': {'request': 'SMEP READ_PROPERTY ALL_CURRENT_STATES 0x0200',
                              'new_tag': 0x7f23, 'new_tag_hex': '0x7f23',
                              'payload_utf8': 'Galaxy Buds4 Pro', 'payload_length': 16,
                              'replaces_tag': 0x0223},
        'why_instruction_proof': 'The property number is loaded by the patched Thumb MOVW instruction, not an image string or NV name.',
        'firmware_uploaded': False, 'modified_instruction_execution_verified': False,
        'audio_export_implemented': False, 'recovery_verified': False,
        'limits': [
            'Only a bounded request-handler slice is emulated; no full boot/RTOS emulation.',
            'All-current-states will omit ordinary STATE_FULL_NAME and include an unknown research tag; personal-name handling is unchanged.',
            'CRC consistency and successful prior D003 data patch do not prove this candidate boots.',
            'Uploader allowlist has deliberately not been changed.',
            'Exact local reversal is not recovery from a nonbooting earbud.'
        ]
    }
    return bytes(result), manifest


if __name__ == '__main__':
    image, manifest = build_instruction((ROOT / SOURCE_NAME).read_bytes())
    dest = ROOT / 'instruction-probe'
    write_new_or_identical(dest / OUTPUT, image)
    write_new_or_identical(dest / 'manifest.json', (json.dumps(manifest, indent=2)+'\n').encode())
    print(json.dumps({k:manifest[k] for k in ('status','output_sha256','changed_bytes','checks')},indent=2))
