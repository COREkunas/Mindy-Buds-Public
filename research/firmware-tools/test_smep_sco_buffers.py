"""Explicitly synthetic R007 wire fixtures, including damaged/conflicting frames."""
import binascii
import json
import struct
import unittest
import uuid
from pathlib import Path
from verify_smep_sco_buffers import verify
from verify_phone_call_probe import sco_buffers

def tlv(t,v):return struct.pack('<HB',t,len(v))+v
def frame(p,flags=0):
    b=b'\x01\x44\x00\x02'+p
    return b'\xfc'+struct.pack('<H',len(b)+2|flags)+b+struct.pack('<H',binascii.crc_hqx(b,0))+b'\xcc'

class ScoBufferParserTests(unittest.TestCase):
    def setUp(self):
        root=Path(__file__).resolve().parents[1]/'sco-buffer-probe'
        self.capture=root/('synthetic-'+uuid.uuid4().hex+'.json')
        self.wire=Path(str(self.capture)+'.rx.bin')
        self.capture.write_text(json.dumps({'utc':'synthetic-fixture'}))
        self.base={550:b"Demo's Buds4 Pro",514:b'\x01',520:b'\x5a',521:b'\x55'}
        self.probe={0x7f28:struct.pack('<I',0x20082000)+b'\xff'*3,
                    0x7f29:struct.pack('<II',480,0x200a2000)+b'\xff',
                    0x7f2a:struct.pack('<IIII',0x20084000,3,0xffffffff,1920)}
    def tearDown(self):
        self.wire.unlink(missing_ok=True);self.capture.unlink(missing_ok=True)
    def parse(self,extra=b'',flags=0,damage=False):
        b=bytearray(frame(b''.join(tlv(k,v) for k,v in {**self.base,**self.probe}.items())+extra,flags))
        if damage:b[-3]^=1
        self.wire.write_bytes(b);return verify(self.capture)
    def test_descriptors_and_scalar_handle(self):
        r=self.parse();s=r['sco_buffers']
        self.assertEqual(s['processed_tx_buffer_pointer'],'0x20082000')
        self.assertEqual(s['mic_capture_dma_pointer'],'0x200a2000')
        self.assertEqual(s['speaker_playback_dma_pointer'],'0x20084000')
        self.assertEqual(s['playback_ramp_handle'],3)
        self.assertEqual(s['btpcm_playback_dma_bytes'],480)
        self.assertEqual(s['speaker_playback_dma_bytes'],1920)
        self.assertFalse(r['audio_exported']);self.assertFalse(s['active_stream_confirmed'])
    def test_exact_lengths_and_conflicts(self):
        for tag in self.probe:
            for size in (0,len(self.probe[tag])-1,len(self.probe[tag])+1):
                with self.subTest(tag=tag,size=size),self.assertRaises(ValueError):
                    sco_buffers({**self.probe,tag:bytes(size)})
        for tag in (0x218,0x222,0x223,0x7f23,0x7f24,0x7f25,0x7f26,0x7f27):
            with self.subTest(conflict=tag),self.assertRaises(ValueError):self.parse(tlv(tag,b''))
    def test_wire_crc_duplicate_fragment_and_truncation(self):
        with self.assertRaises(ValueError):self.parse(damage=True)
        with self.assertRaises(ValueError):self.parse(flags=0x2000)
        with self.assertRaises(ValueError):self.parse(tlv(0x7f28,self.probe[0x7f28]))
        self.parse();self.wire.write_bytes(self.wire.read_bytes()[:-1])
        with self.assertRaises(ValueError):verify(self.capture)
    def test_zero_descriptors_do_not_imply_active_stream(self):
        self.probe={k:bytes(len(v)) for k,v in self.probe.items()}
        s=self.parse()['sco_buffers'];self.assertEqual(s['processed_tx_buffer_pointer'],'0x00000000')
        self.assertFalse(s['active_stream_confirmed']);self.assertTrue(s['descriptors_may_be_stale'])

if __name__=='__main__':unittest.main(verbosity=2)
