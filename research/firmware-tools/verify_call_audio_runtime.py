"""Verify saved R008 CAPS wire replies; no Bluetooth access or recording."""
import argparse
import binascii
import json
import math
import struct
from pathlib import Path


def require(condition, message):
    if not condition:
        raise ValueError(message)


def decode(reply):
    raw = bytes.fromhex(reply['raw_hex'])
    require(len(raw) == 48 and raw[0] == 0xfc and raw[-1] == 0xcc,
            'Invalid CAPS frame size or delimiters')
    header = struct.unpack_from('<H', raw, 1)[0]
    require(header & 0x3ff == 44 and not header & 0x2000 and raw[3] == 1,
            'Invalid SMEP frame header')
    require(binascii.crc_hqx(raw[3:-3], 0) == struct.unpack_from('<H', raw, 45)[0],
            'Invalid CAPS frame CRC16')
    p = raw[4:-3]
    require(p[:5] == bytes.fromhex('44307f0001'), 'Not a successful R008 CAPS reply')
    session, serial, size, flags = struct.unpack_from('<IIHH', p, 5)
    require((session, serial, size, flags) == (0, 0, 24, 0), 'Unexpected CAPS envelope')
    magic, clock, free, context, seconds, headroom = struct.unpack_from('<6I', p, 17)
    require(magic == 0x38303052, 'R008 execution marker absent')
    require((context, seconds, headroom) == (5876, 5, 12288), 'Unexpected memory contract')
    result = dict(clock_ms=clock, heap_free_bytes=free, context_bytes=context,
                  max_seconds=seconds, heap_headroom_bytes=headroom)
    require(all(reply[k] == v for k, v in result.items()), 'Wire and collector fields differ')
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--caps', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    caps = json.loads(args.caps.read_text(encoding='utf-8-sig'))
    require(caps['error'] is None and caps['capture_started'] is False, 'Collector failed or started audio')
    require(len(caps['replies']) == 2, 'Two clock samples required')
    a, b = map(decode, caps['replies'])
    host = caps['host_delta_ms']
    device = (b['clock_ms'] - a['clock_ms']) & 0xffffffff
    require(math.isfinite(host) and 0 < host <= 2500, 'Invalid host observation interval')
    require(0.75 * host <= device <= 1.25 * host, 'Timer differs from host clock')
    require(device == caps['device_delta_ms'], 'Collector clock delta differs')
    needed = b['context_bytes'] + b['heap_headroom_bytes'] + 32
    minimum = min(a['heap_free_bytes'], b['heap_free_bytes'])
    report = dict(observed_utc=caps['utc'], address=caps['address'],
        source=str(args.caps.resolve()), verified_crc16_frames=2,
        r008_instruction_execution_verified=True, hardware_timer_verified=True,
        device_delta_ms=device, host_delta_ms=host,
        clock_difference_percent=100 * (device - host) / host,
        heap_free_bytes_observed=[a['heap_free_bytes'], b['heap_free_bytes']],
        context_bytes=b['context_bytes'], allocation_threshold_bytes=needed,
        minimum_available_above_threshold_bytes=minimum - needed,
        heap_sufficient_at_observation=minimum >= needed,
        physical_ram_allocation_verified=False, capture_started=False,
        actual_call_audio_obtained=False, per_ear_execution_independently_verified=False,
        scope='R008 handler on the responding group endpoint; CAPS does not allocate audio RAM. '
              'Free heap is a snapshot, not proof of a contiguous allocation during a call.')
    args.output.write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
