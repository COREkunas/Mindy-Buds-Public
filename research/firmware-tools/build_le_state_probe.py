"""R006 offline: fixed LE capture configuration reads; no audio-buffer read.

Three existing identity TLVs retain their exact lengths/capacities (7,9,16).
Personal name and remaining status fields are unchanged. No arbitrary memory
address can be selected by a remote request.
"""
import json
import struct
from build_probe import (ROOT,SOURCE_NAME,SOURCE_SHA,SIZE,SEGMENT_START,SEGMENT_SIZE,
                         SANITY_DIGITS_OFFSET,BASE,sha,crc,require,verify_layout_and_crcs,write_new_or_identical)
from build_audio_state_probe import movwide

OUTPUT='R640XXU0AZD2-le-state-R006.OFFLINE.bin'
READS=[
    {'va':0x10215c52,'old':'b7f88e31dab2a44b4ff40671d7f8a801','address':0x200723c4,'length':7,'tag':0x7f25,'replaces':0x218},
    {'va':0x10215c74,'old':'b7f88c31dab29d4b40f22221d7f8a801','address':0x200723cc,'length':9,'tag':0x7f26,'replaces':0x222},
    {'va':0x10215c96,'old':'b7f88a31dab2954b40f22321d7f8a801','address':0x200723d4,'length':16,'tag':0x7f27,'replaces':0x223},
]


def block(row):
    return bytes.fromhex('1846')+struct.pack('<H',0x2200|row['length'])+movwide(3,row['address']&65535)+movwide(3,row['address']>>16,True)+movwide(1,row['tag'])


def build(data):
    require(sha(data)==SOURCE_SHA,'Requires pinned original AZD2')
    verify_layout_and_crcs(data)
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
    m={'schema':1,'profile':'le-state-R006','status':'OFFLINE_ONLY_NOT_FLASHED','source_name':SOURCE_NAME,'source_sha256':SOURCE_SHA,
       'output_name':OUTPUT,'output_sha256':sha(out),'source_size':len(data),'output_size':len(out),'hunks':hunks,
       'changed_bytes':sum(a!=b for a,b in zip(data,out)),'checks':verify_layout_and_crcs(out),'fixed_reads':READS,
       'config_base':'0x200723c0','known_config_fields':{'sample_rate_hz':4,'channels_u8':12,'bits_u8':13,'handler_pointer':24,'dma_buffer_pointer':28,'dma_buffer_bytes':32},
       'source_evidence':['audio-path-analysis/le-stream-process.asm: 0x100e1db8 logs rate/channels/bits and copies 36-byte config into 0x200723c0',
                          'audio-path-analysis/le-capture-open-caller.asm: 0x100df064..0x100df07e stores doubled buffer size at +0x20, buffer pointer at +0x1c and callback at +0x18'],
       'firmware_uploaded':False,'audio_export_implemented':False,'recovery_verified':False,
       'limits':['Config can remain stale after stream close and is not an active-stream flag.',
                 'Fields are copied separately; no atomic multi-field snapshot is guaranteed.',
                 'No DMA-buffer pointer is dereferenced; no PCM sample is exported.',
                 'ALL_CURRENT_STATES omits model/short-name/full-name properties during this diagnostic build; personal-name property is retained.',
                 'No change to allocation size, boot code, audio callbacks or radio scheduling.',
                 'Full boot/RTOS and nonbooting-device recovery are not emulated.']}
    return bytes(out),m


if __name__=='__main__':
    data,m=build((ROOT/SOURCE_NAME).read_bytes());dest=ROOT/'le-state-probe'
    write_new_or_identical(dest/OUTPUT,data);write_new_or_identical(dest/'manifest.json',(json.dumps(m,indent=2)+'\n').encode())
    print(json.dumps({k:m[k] for k in ['profile','output_sha256','changed_bytes','checks']},indent=2))
