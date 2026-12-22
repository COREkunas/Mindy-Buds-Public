"""Pinned AZD2 audio/transport string and literal-reference inventory.

This produces candidates, not a function map or proof that a path is active.
Embedded DSP image strings are not assumed to share the main MCU VA mapping.
"""
import hashlib
import json
import re
import struct
from audit_image import ROOT, BASE, SOURCE_SHA, strings

data = (ROOT / 'FOTA_R640XXU0AZD2.bin').read_bytes()
assert hashlib.sha256(data).hexdigest() == SOURCE_SHA
CODE_END = 3271524
pattern = re.compile(r'(?i)(sco.{0,45}(capture|playback|pcm|process|codec)|'
                     r'(capture|playback|pcm).{0,45}sco|audio_test_dump|audio_dump|'
                     r'app_bt_stream|af_stream_|Tw[af].*(Audio|Hfp|Spp)|'
                     r'spp.{0,30}(send|write)|bt_spp_write|'
                     r'le_audio.{0,45}(playback|capture)|'
                     r'codec.*(dma|handler)|sco_codec|speech_tx_process|speech_rx_process)')
rows = []
references = {}
for offset, value in strings(data):
    if not pattern.search(value): continue
    address = BASE + offset - 28
    refs = [m.start() for m in re.finditer(re.escape(struct.pack('<I', address)), data[:CODE_END]) if m.start() % 4 == 0]
    row = {'file_offset':offset,'main_mapping_candidate':hex(address),'text':value,'main_code_literal_offsets':refs,'loads':[]}
    rows.append(row)
    for ref in refs: references.setdefault(ref, []).append(row)
for offset in range(44, CODE_END-4, 2):
    half = struct.unpack_from('<H',data,offset)[0]
    literal = None
    if half & 0xf800 == 0x4800: literal = ((offset+4)&~3)+(half&255)*4
    elif half in (0xf8df,0xf85f):
        imm=struct.unpack_from('<H',data,offset+2)[0]&4095
        literal=((offset+4)&~3)+(imm if half==0xf8df else -imm)
    if literal in references:
        for row in references[literal]:row['loads'].append({'va':hex(BASE+offset-28),'file_offset':offset,'literal_va':hex(BASE+literal-28)})
dest=ROOT/'audio-path-analysis';dest.mkdir(exist_ok=True)
report={'source_sha256':SOURCE_SHA,'main_code_scan_end':CODE_END,'limitations':['Literal references may be inline-data false positives.','Strings alone do not establish raw PCM access, runtime activation or safe hooks.','No DSP image address mapping, indirect-call graph or memory budget is inferred.'],'strings':rows}
(dest/'inventory.json').write_text(json.dumps(report,indent=2)+'\n')
print(json.dumps({'candidates':len(rows),'with_main_literal_loads':sum(bool(r['loads']) for r in rows),'priority':[{'text':r['text'],'loads':[p['va'] for p in r['loads']]} for r in rows if re.search(r'(?i)(sco_codec|audio_test_dump|af_stream_|audio_dump|speech_[tr]x_process|spp.*send|bt_spp_write)',r['text'])][:65]},indent=2))
