"""Independently verify Android probe wire records; state metadata is not PCM."""
import argparse
import binascii
import hashlib
import json
import struct
from pathlib import Path


def decode_frame(raw):
    if len(raw) < 10 or raw[0] != 0xfc or raw[-1] != 0xcc:
        raise ValueError('Invalid SMEP envelope')
    header = struct.unpack_from('<H', raw, 1)[0]
    if (header & 1023) + 4 != len(raw) or header & 0x2000:
        raise ValueError('Invalid length or fragmented reply')
    if binascii.crc_hqx(raw[3:-3], 0) != struct.unpack_from('<H', raw, len(raw)-3)[0]:
        raise ValueError('Wire CRC mismatch')
    if raw[3:7] != b'\x01\x44\x00\x02':
        raise ValueError('Not an ALL_CURRENT_STATES reply')
    p, at, end = {}, 7, len(raw)-3
    while at < end:
        if at+3 > end:
            raise ValueError('Truncated TLV header')
        tag, size = struct.unpack_from('<HB', raw, at)
        at += 3
        if tag in p or at+size > end:
            raise ValueError('Duplicate or truncated TLV')
        p[tag] = raw[at:at+size]
        at += size
    return p


def sco_state(p):
    raw = p.get(0x7f24, b'')
    if len(raw) != 16 or any(t in p for t in [0x223, 0x7f23, 0x7f25, 0x7f26, 0x7f27, 0x7f28, 0x7f29, 0x7f2a]):
        raise ValueError('Missing or ambiguous R005 marker')
    if raw[4] not in (0, 1):
        raise ValueError('Unknown SCO ready value')
    buffer, ready_word, hz, ramp = struct.unpack('<IIII', raw)
    return dict(diagnostic_pcm_export=False, profile='audio-state-R005', ready=bool(raw[4]),
                sample_rate_hz=hz, shared_buffer_pointer=f'0x{buffer:08x}',
                tx_ramp_handle=ramp, raw_hex=raw.hex())


def sco_buffers(p):
    tags = {0x7f28:7, 0x7f29:9, 0x7f2a:16}
    if any(len(p.get(t,b'')) != n for t,n in tags.items()) or any(
            t in p for t in [0x218,0x222,0x223,0x7f23,0x7f24,0x7f25,0x7f26,0x7f27]):
        raise ValueError('Missing or ambiguous R007 markers')
    tx = struct.unpack_from('<I', p[0x7f28])[0]
    bt_bytes, mic = struct.unpack_from('<II', p[0x7f29])
    speaker, ramp, unclassified, speaker_bytes = struct.unpack('<IIII', p[0x7f2a])
    return dict(diagnostic_pcm_export=False, profile='sco-buffers-R007',
                processed_tx_buffer_pointer=f'0x{tx:08x}',
                btpcm_playback_dma_bytes=bt_bytes, mic_capture_dma_pointer=f'0x{mic:08x}',
                speaker_playback_dma_pointer=f'0x{speaker:08x}', speaker_playback_dma_bytes=speaker_bytes,
                playback_ramp_handle=ramp, active_stream_confirmed=False, descriptors_may_be_stale=True)


def audio_state(p):
    if any(t in p for t in [0x7f28,0x7f29,0x7f2a]):
        return sco_buffers(p)
    return sco_state(p)


def verify(path, live=False):
    data = path.read_bytes()
    if len(data) > 2*1024*1024:
        raise ValueError('Log exceeds bounded probe size')
    partial = 0
    if not data.endswith(b'\n'):
        if not live:
            raise ValueError('Incomplete final log line')
        complete = data.rfind(b'\n')+1
        partial = len(data)-complete
        data = data[:complete]
    events = [json.loads(line) for line in data.splitlines()]
    if not events or events[0].get('event') != 'start' or events[0].get('schema') != 1:
        raise ValueError('Missing log start')
    if events[0].get('address') not in ['02:00:00:00:00:01', '02:00:00:00:00:02']:
        raise ValueError('Unexpected device')
    states, timeline, modes, previous = [], [], {}, None
    last_time = -1
    ended = False
    for e in events:
        if ended or e['elapsed_ms'] < last_time:
            raise ValueError('Out-of-order events')
        last_time = e['elapsed_ms']
        if e['event'] == 'end':
            ended = True
            if e['replies'] != len(states):
                raise ValueError('Reply count mismatch')
        if e['event'] != 'state':
            continue
        if len(states) >= 120 or e['index'] != len(states)+1:
            raise ValueError('Invalid state index or budget')
        if e['tx_hex'] != 'fc0600014400029b97cc':
            raise ValueError('Unexpected command')
        wire = bytes.fromhex(e['rx_frame_hex'])
        props = decode_frame(wire)
        if e['properties'] != {f'{k:04x}':v.hex() for k,v in props.items()}:
            raise ValueError('Parsed properties differ from raw frame')
        decoded = audio_state(props)
        logged_state = dict(e['audio_state'])
        # APK 0.2.1 mislabeled the scalar ramp handle as a pointer. Preserve
        # the original log, but normalize the independent verified report.
        if 'tx_ramp_pointer' in logged_state:
            logged_state['tx_ramp_handle'] = int(logged_state.pop('tx_ramp_pointer'),16)
        if decoded != logged_state:
            raise ValueError('Android audio-state decode differs from wire')
        audio = e['phone_audio']
        mode = audio.get('mode')
        modes[str(mode)] = modes.get(str(mode),0)+1
        device = audio.get('reported_communication_device')
        row = dict(index=e['index'], utc=e['utc'], elapsed_ms=e['elapsed_ms'],
                   phone_audio_mode=mode, communication_device=device, sco_state=decoded)
        states.append(row)
        probe_hex = {f'{k:04x}':v.hex() for k,v in props.items() if 0x7f24 <= k <= 0x7f2a}
        current = (mode, json.dumps(device, sort_keys=True), json.dumps(probe_hex, sort_keys=True))
        if current != previous:
            timeline.append(row)
            previous = current
    if not live and not ended:
        raise ValueError('Probe did not finish')
    return dict(file=str(path), sha256=hashlib.sha256(path.read_bytes()).hexdigest(),
                states=len(states), raw_crc_valid_frames=len(states),
                all_states_cross_checked=True, completed_log=ended,
                final_event=events[-1] if ended else None, partial_bytes_ignored=partial,
                mode_state_counts=modes, phone_reported_call_mode_states=sum(s['phone_audio_mode'] in (2,3) for s in states),
                sco_ready_states=sum(s['sco_state'].get('ready',False) for s in states),
                sco_ready_field_observed=any('ready' in s['sco_state'] for s in states),
                timeline=timeline, diagnostic_pcm_export_verified=False, both_call_directions_recorded=False,
                limits=['Android mode/device fields are system reports, not PCM samples.',
                        'The word at 0x200554a4 is a ramp handle (slot index + 1), not a RAM pointer; earlier APK labels are corrected here.',
                        'SCO state does not describe LE Audio, and its sample rate can remain stale.',
                        'R007 descriptors can remain stale after a call; pointer values do not prove valid audio or live buffer ownership.',
                        'A decoded marker proves the responding service path, not per-ear full firmware readback.'])


if __name__ == '__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--capture',type=Path,required=True)
    p.add_argument('--output',type=Path,required=True)
    p.add_argument('--live',action='store_true')
    a=p.parse_args(); report=verify(a.capture,a.live)
    a.output.write_text(json.dumps(report,indent=2,ensure_ascii=False)+'\n',encoding='utf-8')
    print(json.dumps(report,indent=2,ensure_ascii=False))
