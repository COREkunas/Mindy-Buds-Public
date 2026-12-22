import copy
import binascii
import json
import struct
import uuid
import unittest
from pathlib import Path
from verify_phone_call_probe import verify, decode_frame, sco_buffers

BASE=Path(__file__).resolve().parents[1]/'phone-call-probe/phone-logs/probe-00000000-0000-0000-0000-000000000000.jsonl'

class PhoneProbeTests(unittest.TestCase):
    def setUp(self):
        self.path=BASE.parent.parent/('test-scratch-'+uuid.uuid4().hex+'.jsonl')
        self.events=[json.loads(line) for line in BASE.read_text().splitlines()]
    def tearDown(self):self.path.unlink(missing_ok=True)
    def save(self,events=None):
        self.path.write_text(''.join(json.dumps(e)+'\n' for e in (events if events is not None else self.events)),encoding='utf-8')
    def test_real_baseline(self):
        self.save();r=verify(self.path)
        self.assertEqual(r['states'],15);self.assertEqual(r['sco_ready_states'],0)
        self.assertFalse(r['diagnostic_pcm_export_verified'])
    def test_raw_crc_and_declared_decode_are_independent(self):
        for alteration in ['wire','decode','properties']:
            with self.subTest(alteration=alteration):
                events=copy.deepcopy(self.events);e=next(e for e in events if e['event']=='state')
                if alteration=='wire':
                    b=bytearray.fromhex(e['rx_frame_hex']);b[15]^=1;e['rx_frame_hex']=b.hex()
                elif alteration=='decode':e['audio_state']['ready']=True
                else:e['properties']['7f24']='00'*16
                self.save(events)
                with self.assertRaises(ValueError):verify(self.path)
    def test_counts_and_order(self):
        self.events[-1]['replies']=14;self.save()
        with self.assertRaises(ValueError):verify(self.path)
        self.events[-1]['replies']=15;self.events[-1]['elapsed_ms']=0;self.save()
        with self.assertRaises(ValueError):verify(self.path)
    def test_incomplete_live_log_is_explicit(self):
        self.save(self.events[:-1]);self.path.write_bytes(self.path.read_bytes()+b'{"event":')
        with self.assertRaises(ValueError):verify(self.path)
        r=verify(self.path,live=True);self.assertEqual(r['states'],15)
        self.assertFalse(r['completed_log']);self.assertGreater(r['partial_bytes_ignored'],0)
    def test_synthetic_r007_log_uses_raw_words_without_claiming_ready(self):
        for e in self.events:
            if e['event']!='state':continue
            p=decode_frame(bytes.fromhex(e['rx_frame_hex']))
            for tag in (0x218,0x222,0x223,0x7f24):p.pop(tag,None)
            p.update({0x7f28:struct.pack('<I',0x20082000)+b'\0'*3,
                      0x7f29:struct.pack('<II',480,0x200a2000)+b'\0',
                      0x7f2a:struct.pack('<IIII',0x20084000,3,0,1920)})
            body=b'\x01\x44\x00\x02'+b''.join(struct.pack('<HB',k,len(v))+v for k,v in p.items())
            e['rx_frame_hex']=(b'\xfc'+struct.pack('<H',len(body)+2)+body+
                               struct.pack('<H',binascii.crc_hqx(body,0))+b'\xcc').hex()
            e['properties']={f'{k:04x}':v.hex() for k,v in p.items()}
            e['audio_state']=sco_buffers(p)
        self.save();r=verify(self.path)
        self.assertEqual(r['states'],15);self.assertFalse(r['sco_ready_field_observed'])
        self.assertFalse(r['both_call_directions_recorded'])
        first=next(e for e in self.events if e['event']=='state')
        first['audio_state']['speaker_playback_dma_bytes']=1921;self.save()
        with self.assertRaises(ValueError):verify(self.path)

if __name__=='__main__':unittest.main()
