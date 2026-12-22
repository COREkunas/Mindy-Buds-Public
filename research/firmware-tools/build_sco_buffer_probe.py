"""R007 offline: read fixed SCO buffer descriptor words, never audio pointers."""
import json
import struct
from build_probe import (ROOT,SOURCE_NAME,SOURCE_SHA,SIZE,SEGMENT_SIZE,SANITY_DIGITS_OFFSET,
                         BASE,sha,crc,require,verify_layout_and_crcs,write_new_or_identical)
from build_le_state_probe import block

OUTPUT='R640XXU0AZD2-sco-buffers-R007.OFFLINE.bin'
READS=[
    {'va':0x10215c52,'old':'b7f88e31dab2a44b4ff40671d7f8a801','address':0x200a83d4,'length':7,'tag':0x7f28,'replaces':0x218},
    {'va':0x10215c74,'old':'b7f88c31dab29d4b40f22221d7f8a801','address':0x200a8394,'length':9,'tag':0x7f29,'replaces':0x222},
    {'va':0x10215c96,'old':'b7f88a31dab2954b40f22321d7f8a801','address':0x200a83ac,'length':16,'tag':0x7f2a,'replaces':0x223},
]

def build(data):
    require(sha(data)==SOURCE_SHA,'Requires pinned original AZD2');verify_layout_and_crcs(data)
    out=bytearray(data);hunks=[]
    def replace(offset,value,purpose):
        old=bytes(out[offset:offset+len(value)]);out[offset:offset+len(value)]=value
        hunks.append({'offset':offset,'offset_hex':hex(offset),'old_hex':old.hex(),'new_hex':value.hex(),'purpose':purpose})
    for row in READS:
        offset=row['va']-BASE+28
        require(data[offset:offset+16]==bytes.fromhex(row['old']),'Unexpected request slice')
        require(data[offset-14:offset]==bytes.fromhex('03461a46d7f8a8311344c7f8a831'),'Unexpected output-pointer predecessor')
        replace(offset,block(row),f"Fixed {row['length']}-byte read from {row['address']:#x}, tag {row['tag']:#x}")
    for addr,string in [(0x104beb84,b'SM-R640\0'),(0x104beb8c,b'Buds4 Pro\0'),(0x104beb98,b'Galaxy Buds4 Pro\0')]:
        off=addr-BASE+28;require(data[off:off+len(string)]==string,'Original allocation length changed')
    replace(SANITY_DIGITS_OFFSET,f'{crc(out[28:SANITY_DIGITS_OFFSET]):08X}'.encode(),'Internal image CRC')
    outer=struct.pack('<I',crc(out[28:28+SEGMENT_SIZE]));replace(16,outer,'Segment CRC');replace(SIZE-4,outer,'Trailer CRC')
    manifest={'schema':1,'profile':'sco-buffers-R007','status':'OFFLINE_ONLY_NOT_FLASHED','source_name':SOURCE_NAME,'source_sha256':SOURCE_SHA,
        'output_name':OUTPUT,'output_sha256':sha(out),'source_size':len(data),'output_size':len(out),'hunks':hunks,
        'changed_bytes':sum(a!=b for a,b in zip(data,out)),'checks':verify_layout_and_crcs(out),'fixed_reads':READS,
        'known_fields':{
            '0x7f28':{'offset_0_u32':'processed TX working-buffer pointer at 0x200a83d4','offset_4_3bytes':'unclassified partial word; not a complete pointer'},
            '0x7f29':{'offset_0_u32':'BTPCM playback DMA buffer byte count at 0x200a8394','offset_4_u32':'microphone capture DMA buffer pointer at 0x200a8398','offset_8_u8':'unclassified state byte'},
            '0x7f2a':{'offset_0_u32':'speaker playback DMA buffer pointer at 0x200a83ac','offset_4_u32':'playback ramp handle, not pointer','offset_8_u32':'timing/state word; unclassified','offset_12_u32':'speaker playback DMA buffer byte count at 0x200a83b8'}},
        'source_evidence':['sco-buffer-allocation.asm: 0x10194942..0x1019494e capture pointer and size',
            'sco-buffer-allocation.asm: 0x101949ba..0x101949c6 speaker playback pointer and size',
            'sco-buffer-allocation.asm: 0x10194c38..0x10194c44 TX workspace allocation is half the BTPCM playback size',
            'sco-uplink-caller.asm: 0x101940da..0x1019411e TX working pointer passed as fifth argument to 0x100a4ff8',
            'sco-downlink-caller.asm: 0x101945cc..0x101945d8 playback-half pointer passed to 0x100a4ec0'],
        'motivating_live_evidence':'phone-call-probe/call-verification.json: SCO ready at 16000 Hz while resampling workspace pointer stays zero',
        'firmware_uploaded':False,'audio_export_implemented':False,'recovery_verified':False,
        'limits':['Only fixed global descriptor bytes are copied. No contained pointer is dereferenced.',
            'RAM values and buffer lifetime have not been observed with this candidate.',
            'A half-buffer copy without sequence/timing synchronization is not a continuous recording.',
            'This replaces R005 probe tags and three identity properties; personal name is retained.',
            'No changes to response allocation size, audio callbacks, boot code or radio scheduling.',
            'Full boot/RTOS and nonbooting-device recovery are not emulated.']}
    return bytes(out),manifest

if __name__=='__main__':
    data,m=build((ROOT/SOURCE_NAME).read_bytes());dest=ROOT/'sco-buffer-probe'
    write_new_or_identical(dest/OUTPUT,data);write_new_or_identical(dest/'manifest.json',(json.dumps(m,indent=2)+'\n').encode())
    print(json.dumps({k:m[k] for k in ['profile','output_sha256','changed_bytes','checks']},indent=2))
