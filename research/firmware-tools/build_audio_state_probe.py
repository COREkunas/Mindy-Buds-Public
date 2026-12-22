"""R005: fixed 16-byte SCO-state observation, with no audio-loop changes.

Offline builder only. No address/length is accepted from a Bluetooth request.
Reuses the exact 19-byte TLV capacity reserved for the stock full-name field.
"""
import json
import struct
from build_probe import (ROOT, SOURCE_NAME, SOURCE_SHA, SIZE, SEGMENT_START,
                         SEGMENT_SIZE, SANITY_DIGITS_OFFSET, BASE, sha, crc,
                         require, verify_layout_and_crcs, write_new_or_identical)

VA = 0x10215c96
OFFSET = VA - BASE + SEGMENT_START
OLD = bytes.fromhex('b7f88a31dab2954b40f22321d7f8a801')
STATE = 0x20055498
STATE_SIZE = 16
TAG = 0x7f24
OUTPUT = 'R640XXU0AZD2-audio-state-R005.OFFLINE.bin'


def movwide(rd, value, top=False):
    require(0 <= rd < 16 and 0 <= value <= 0xffff, 'Invalid MOVW/MOVT operand')
    return struct.pack('<HH', (0xf2c0 if top else 0xf240) | ((value >> 1) & 0x0400) | (value >> 12),
                       ((value << 4) & 0x7000) | (rd << 8) | (value & 0xff))


# At entry, r3 is the current output pointer: the immediately preceding ADD/STR
# calculated and saved it. Preserve that value before loading the fixed address.
NEW = bytes.fromhex('18461022') + movwide(3, STATE & 0xffff) + movwide(3, STATE >> 16, True) + movwide(1, TAG)
assert len(OLD) == len(NEW) == 16


def build_audio_state(data):
    require(sha(data) == SOURCE_SHA, 'Requires exact original AZD2')
    verify_layout_and_crcs(data)
    require(data[OFFSET:OFFSET+16] == OLD, 'Unexpected request-handler slice')
    require(data[OFFSET-14:OFFSET] == bytes.fromhex('03461a46d7f8a8311344c7f8a831'), 'Output-pointer predecessor changed')
    require(data[OFFSET+16:OFFSET+20] == bytes.fromhex('fef7c1f8'), 'TLV callee changed')
    require(data[0x104beb98-BASE+28:0x104beb98-BASE+28+17] == b'Galaxy Buds4 Pro\0', 'Stock field capacity changed')
    result = bytearray(data)
    hunks = []

    def replace(offset, value, purpose):
        old = bytes(result[offset:offset+len(value)])
        result[offset:offset+len(value)] = value
        hunks.append({'offset': offset, 'offset_hex': hex(offset), 'old_hex': old.hex(),
                      'new_hex': value.hex(), 'purpose': purpose})

    replace(OFFSET, NEW, 'Return fixed SCO state words in existing 16-byte field, tag 0x7f24')
    replace(SANITY_DIGITS_OFFSET, f'{crc(result[28:SANITY_DIGITS_OFFSET]):08X}'.encode(), 'Internal image CRC')
    outer = struct.pack('<I', crc(result[28:28+SEGMENT_SIZE]))
    replace(16, outer, 'FOTA segment CRC')
    replace(SIZE-4, outer, 'FOTA trailer CRC')
    manifest = {
        'schema': 1, 'profile': 'audio-state-R005', 'status': 'OFFLINE_ONLY_NOT_FLASHED',
        'source_name': SOURCE_NAME, 'source_sha256': SOURCE_SHA,
        'output_name': OUTPUT, 'output_sha256': sha(result),
        'source_size': len(data), 'output_size': len(result),
        'instruction_va': hex(VA), 'instruction_file_offset': OFFSET,
        'hunks': hunks, 'changed_bytes': sum(a != b for a,b in zip(data,result)),
        'checks': verify_layout_and_crcs(result),
        'fixed_read': {'address': hex(STATE), 'bytes': STATE_SIZE, 'tag': hex(TAG),
                       'fields': ['shared resampling buffer pointer (not dereferenced)',
                                  'ready byte plus three unclassified padding bytes',
                                  'SCO sample rate (uint32 Hz)', 'TX ramp handle (slot index + 1, not a pointer)']},
        'scope': 'Request-time read of four existing static SRAM words; no SRAM writes apart from original response/stack, no pointer dereference, allocation, audio-loop hook or extra reply capacity.',
        'expected_response': 'SMEP ALL_CURRENT_STATES replaces 0x0223 with 0x7f24, same 16-byte payload length.',
        'firmware_uploaded': False, 'audio_export_implemented': False, 'recovery_verified': False,
        'limits': ['Static state can change while copied; values are observations, not an atomic audio snapshot.',
                   'This SCO state may remain inactive for LE Audio.',
                   'No free-RAM measurement or PCM export is provided.',
                   'No whole RTOS/boot/radio emulation or nonbooting-device recovery.']}
    return bytes(result), manifest


if __name__ == '__main__':
    image, manifest = build_audio_state((ROOT / SOURCE_NAME).read_bytes())
    dest = ROOT / 'audio-state-probe'
    write_new_or_identical(dest / OUTPUT, image)
    write_new_or_identical(dest / 'manifest.json', (json.dumps(manifest, indent=2)+'\n').encode())
    print(json.dumps({k:manifest[k] for k in ('status','output_sha256','changed_bytes','checks')},indent=2))
