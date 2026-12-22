"""Offline R005 parser checks using a labelled synthetic wire fixture."""
import binascii
import json
import struct
import tempfile
import unittest
from pathlib import Path
from build_probe import ROOT
from verify_transfer import frames
from verify_smep_audio_state import verify


def frame(payload):
    body=b'\x01'+payload
    return b'\xfc'+struct.pack('<H',len(body)+2)+body+struct.pack('<H',binascii.crc_hqx(body,0))+b'\xcc'


def tlv(tag,value): return struct.pack('<HB',tag,len(value))+value


class AudioStateParserTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(dir=ROOT/'audio-state-probe')
        self.capture=Path(self.tmp.name)/'synthetic.json'
        self.capture.write_text(json.dumps({'utc':'synthetic-test-only'}))
        self.base=tlv(550,b"Demo's Buds4 Pro")+tlv(514,b'\x01')+tlv(520,b'd')+tlv(521,b'd')

    def tearDown(self): self.tmp.cleanup()

    def parse(self,payload,damage=False):
        data=bytearray(frame(b'\x44\x00\x02'+payload))
        if damage:data[-3]^=1
        Path(str(self.capture)+'.rx.bin').write_bytes(data)
        return verify(self.capture)

    def test_idle_and_active_states(self):
        for state in [bytes(16),struct.pack('<IIII',0x20081200,1,16000,0x20085000)]:
            result=self.parse(self.base+tlv(0x7f24,state))
            self.assertTrue(result['runtime_state_verified'])
            self.assertEqual(result['sco_state']['ready'],bool(state[4]))
            self.assertFalse(result['audio_exported'])

    def test_rejects_old_marker(self):
        with self.assertRaises(ValueError):self.parse(self.base+tlv(0x7f23,b'Galaxy Buds4 Pro'))

    def test_rejects_bad_crc_or_length(self):
        with self.assertRaises(ValueError):self.parse(self.base+tlv(0x7f24,bytes(16)),True)
        with self.assertRaises(ValueError):self.parse(self.base+tlv(0x7f24,bytes(15)))

    def test_rejects_duplicates_and_bad_ready(self):
        state=tlv(0x7f24,bytes(16))
        with self.assertRaises(ValueError):self.parse(self.base+state+state)
        with self.assertRaises(ValueError):self.parse(self.base+tlv(0x7f24,struct.pack('<IIII',0,255,0,0)))


if __name__=='__main__':unittest.main(verbosity=2)
