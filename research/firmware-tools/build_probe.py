"""Build or reverse an OFFLINE-ONLY diagnostic code probe for R640 AZD2.

No device, Bluetooth, uploader or firmware-execution interface is present.
Recomputed CRCs establish file consistency, not device acceptance or recoverability.
"""
import argparse
import hashlib
import json
import struct
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE_SHA = 'b91289cd445449485087aa380559eea167e5c0009ecdb912139d11212e02749f'
SIZE = 8968784
SEGMENT_START = 28
SEGMENT_SIZE = 8968752
CODE_OFFSET = 0x83386
STRING_OFFSET = 0x36e384
SANITY_DIGITS_OFFSET = 8968614
BASE = 0x10020000
SOURCE_NAME = 'FOTA_R640XXU0AZD2.bin'
OUTPUT_NAME = 'R640XXU0AZD2-labprobe-OFFLINE-UNVERIFIED.candidate.bin'


def sha(data):
    return hashlib.sha256(data).hexdigest()


def crc(data):
    return zlib.crc32(data) & 0xffffffff


def require(condition, message):
    if not condition:
        raise ValueError(message)


def verify_layout_and_crcs(data):
    require(len(data) == SIZE, 'Wrong image size')
    require(struct.unpack_from('<III', data) == (0xcafecafe, SIZE, 1), 'Wrong container')
    segid, stored, offset, length = struct.unpack_from('<IIII', data, 12)
    require((segid, offset, length) == (6, SEGMENT_START, SEGMENT_SIZE), 'Wrong segment table')
    segment_crc = crc(data[offset:offset+length])
    require(stored == segment_crc, 'Segment CRC mismatch')
    require(struct.unpack_from('<I', data, SIZE-4)[0] == segment_crc, 'Trailer CRC mismatch')
    require(data[SANITY_DIGITS_OFFSET-17:SANITY_DIGITS_OFFSET] == b'CRC32_OF_IMAGE=0x',
            'Missing outer-image sanity marker')
    try:
        sanity = int(data[SANITY_DIGITS_OFFSET:SANITY_DIGITS_OFFSET+8], 16)
    except ValueError as exc:
        raise ValueError('Invalid sanity CRC digits') from exc
    actual = crc(data[SEGMENT_START:SANITY_DIGITS_OFFSET])
    require(sanity == actual, 'Internal image CRC mismatch')
    require(struct.unpack_from('<I', data, SEGMENT_START+12)[0] == 0x108ad808,
            'Wrong build-info pointer')
    return {'segment_crc32': f'{segment_crc:08X}', 'trailer_crc32': f'{segment_crc:08X}',
            'internal_crc32': f'{actual:08X}', 'size': len(data)}


def build(data):
    require(sha(data) == SOURCE_SHA, 'Source is not the exact unmodified AZD2 research image')
    verify_layout_and_crcs(data)
    require(data[CODE_OFFSET:CODE_OFFSET+12] == bytes.fromhex('039a03465a494320b2f7d1f9'),
            'Unexpected code context')
    label = b'BOOTMODE: HW %d SW:%x \n'
    require(data[STRING_OFFSET:STRING_OFFSET+len(label)] == label,
            'Unexpected format string')
    result = bytearray(data)
    hunks = []

    def replace(offset, new, purpose):
        old = bytes(result[offset:offset+len(new)])
        require(len(old) == len(new), 'Patch would resize image')
        result[offset:offset+len(new)] = new
        hunks.append({'offset': offset, 'offset_hex': hex(offset),
                      'old_hex': old.hex(), 'new_hex': new.hex(), 'purpose': purpose})

    # Thumb LDR r2,[sp,#12] -> MOVS r2,#165. R2 is the log's HW argument only.
    # The following MOVS r0,#67 replaces N/Z before BL, while C/V remain unchanged.
    # The real HW value remains at SP+12 and is reloaded at VA 0x100a337e.
    replace(CODE_OFFSET, bytes.fromhex('a522'), 'Code: pass sentinel 165 to this log call')
    replace(STRING_OFFSET, b'LABPROBE', 'Data: label the altered log as a probe')
    replace(SANITY_DIGITS_OFFSET,
            f'{crc(result[SEGMENT_START:SANITY_DIGITS_OFFSET]):08X}'.encode('ascii'),
            'Recompute internal CRC through the CRC32_OF_IMAGE=0x prefix')
    outer = struct.pack('<I', crc(result[SEGMENT_START:SEGMENT_START+SEGMENT_SIZE]))
    replace(16, outer, 'Recompute FOTA segment CRC')
    replace(SIZE-4, outer, 'Repeat segment CRC in container trailer')
    result = bytes(result)
    verified = verify_layout_and_crcs(result)
    changed = [i for i, (x, y) in enumerate(zip(data, result)) if x != y]
    allowed = {i for h in hunks for i in range(h['offset'], h['offset']+len(bytes.fromhex(h['old_hex'])))}
    require(set(changed) <= allowed, 'Unexpected changed bytes')
    manifest = {
        'schema': 1, 'status': 'OFFLINE_CANDIDATE_NOT_APPROVED_FOR_DEVICE_INSTALLATION',
        'source_name': SOURCE_NAME, 'source_sha256': SOURCE_SHA,
        'output_name': OUTPUT_NAME, 'output_sha256': sha(result),
        'source_size': len(data), 'output_size': len(result),
        'installed_device_version': 'R640XXU0AZA9', 'patch_base_version': 'R640XXU0AZD2',
        'device_version_matches': False, 'device_flashed': False, 'device_execution_verified': False,
        'recovery_verified': False, 'cryptographic_acceptance_verified': False,
        'code_virtual_address': '0x100a336a', 'code_file_offset': CODE_OFFSET,
        'before_instruction': 'ldr r2, [sp, #0xc]', 'after_instruction': 'movs r2, #0xa5',
        'expected_runtime_marker': 'LABPROBE: HW 165 SW:<original software boot-mode hex>',
        'runtime_marker_observed': False,
        'purpose': 'Observe a changed ARM instruction supplying a diagnostic argument; no audio functionality',
        'changed_bytes': len(changed), 'hunks': hunks, 'checks': verified,
        'critical_limits': [
            'A consistent CRC is not a signature and does not prove the boot chain accepts this image.',
            'The application image does not establish boot-ROM or separate-loader security/recovery policy.',
            'Reversing the file patch on the PC is NOT recovery of a nonbooting earbud.',
            'A diagnostic core dump is NOT a complete flash backup.',
            'Startup log availability over the existing trace downloader is not yet verified.',
            'Only static local analysis has been performed on the modified instruction.',
        ],
    }
    return result, manifest


def reverse(candidate, manifest):
    require(manifest.get('schema') == 1, 'Unknown patch manifest')
    require(manifest.get('source_sha256') == SOURCE_SHA, 'Wrong manifest source')
    require(len(candidate) == SIZE and sha(candidate) == manifest['output_sha256'],
            'Candidate hash/size mismatch')
    data = bytearray(candidate)
    for h in reversed(manifest['hunks']):
        offset = h['offset']
        old, new = bytes.fromhex(h['old_hex']), bytes.fromhex(h['new_hex'])
        require(len(old) == len(new) and 0 <= offset <= SIZE-len(new), 'Invalid hunk')
        require(data[offset:offset+len(new)] == new, 'Candidate hunk mismatch')
        data[offset:offset+len(old)] = old
    require(sha(data) == SOURCE_SHA, 'Reversed file does not match original source hash')
    verify_layout_and_crcs(data)
    return bytes(data)


def write_new_or_identical(path, data):
    if path.exists():
        require(path.read_bytes() == data, f'Refusing to overwrite different existing file: {path}')
    else:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    commands = p.add_subparsers(dest='action', required=True)
    b = commands.add_parser('build')
    b.add_argument('--source', type=Path, default=ROOT / SOURCE_NAME)
    b.add_argument('--out', type=Path, default=ROOT / 'offline-probe')
    r = commands.add_parser('reverse', help='Reverse a LOCAL FILE; never restores hardware')
    r.add_argument('--candidate', required=True, type=Path)
    r.add_argument('--manifest', required=True, type=Path)
    r.add_argument('--out', required=True, type=Path)
    args = p.parse_args()
    if args.action == 'build':
        candidate, manifest = build(args.source.read_bytes())
        write_new_or_identical(args.out / OUTPUT_NAME, candidate)
        write_new_or_identical(args.out / 'manifest.json',
                               (json.dumps(manifest, indent=2)+'\n').encode('utf-8'))
        print(json.dumps({k: manifest[k] for k in ('status','output_sha256','changed_bytes','checks')}, indent=2))
    else:
        original = reverse(args.candidate.read_bytes(), json.loads(args.manifest.read_text('utf-8')))
        write_new_or_identical(args.out, original)
        print(f'Local file restored exactly: SHA256 {sha(original)}. No device was accessed.')


if __name__ == '__main__':
    main()
