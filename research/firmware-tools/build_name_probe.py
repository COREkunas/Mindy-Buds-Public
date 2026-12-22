"""Build the user-requested firmware name probe; no communication with devices."""
import json
import struct
from build_probe import (ROOT, SOURCE_NAME, SOURCE_SHA, SIZE, SEGMENT_START, SEGMENT_SIZE,
    SANITY_DIGITS_OFFSET, BASE, sha, crc, require, verify_layout_and_crcs, write_new_or_identical)

NAME = b'Buds4 Pro LAB002'
OUTPUT_NAME = 'R640XXU0AZD2-name-LAB002.candidate.bin'
PATCH1_VA = 0x10319e1c
PATCH2_VA = 0x10319e90
NAME_OFFSET = 5112492


def branch(from_va, to_va):
    delta=to_va-from_va-4
    require(delta%2==0 and -2048<=delta<=2046,'Thumb branch out of range')
    return struct.pack('<H',0xe000 | ((delta//2)&0x7ff))+bytes.fromhex('00bf')


def build_name(data):
    require(sha(data)==SOURCE_SHA,'This probe requires the pinned original AZD2 image')
    verify_layout_and_crcs(data)
    edits=[
        (PATCH1_VA-BASE+28,bytes.fromhex('06f030f9'),branch(PATCH1_VA,0x10319e82),
         'Normal-mode getter calls the existing default-name constructor; original NULL checks and lost-mode branch remain intact'),
        (PATCH2_VA-BASE+28,bytes.fromhex('06f0fcf8'),branch(PATCH2_VA,0x10319f92),
         'Return success after filling caller buffer and length; skip persisting generated name to NVRAM'),
        (NAME_OFFSET,b'Galaxy Buds4 Pro',NAME,'Existing default name string, identical length, original terminator retained'),
    ]
    out=bytearray(data);hunks=[]
    def patch(off,old,new,purpose):
        require(len(old)==len(new) and bytes(out[off:off+len(old)])==old,'Unexpected patch context')
        out[off:off+len(new)]=new
        hunks.append({'offset':off,'offset_hex':hex(off),'old_hex':old.hex(),'new_hex':new.hex(),'purpose':purpose})
    for args in edits:patch(*args)
    patch(SANITY_DIGITS_OFFSET,data[SANITY_DIGITS_OFFSET:SANITY_DIGITS_OFFSET+8],
          f'{crc(out[28:SANITY_DIGITS_OFFSET]):08X}'.encode(),'Internal sanity CRC')
    outer=struct.pack('<I',crc(out[28:28+SEGMENT_SIZE]))
    patch(16,data[16:20],outer,'FOTA segment CRC')
    patch(SIZE-4,data[-4:],outer,'FOTA trailer CRC')
    checks=verify_layout_and_crcs(out)
    manifest={'schema':1,'profile':'name-LAB002','source_name':SOURCE_NAME,'source_sha256':SOURCE_SHA,
        'output_name':OUTPUT_NAME,'output_sha256':sha(out),'source_size':len(data),'output_size':len(out),
        'expected_name':NAME.decode(),'expected_installed_version':'R640XXU0AZD2',
        'name_set_command_used':False,'nvram_name_write_added':False,
        'lost_mode_path_retained':True,'null_pointer_checks_retained':True,
        'code_function':'TwaBt_getPersonalDeviceName','code_virtual_address':'0x10319df8',
        'hunks':hunks,'checks':checks,'changed_bytes':sum(x!=y for x,y in zip(data,out)),
        'limits':['Offline build record; deployment results are recorded separately.',
          'Normal mode name getter is overridden; Windows may keep a cached old device name.',
          'Full-system emulation and nonbooting-device recovery are not established.']}
    return bytes(out),manifest


if __name__=='__main__':
    out,manifest=build_name((ROOT/SOURCE_NAME).read_bytes())
    dest=ROOT/'name-probe'
    write_new_or_identical(dest/OUTPUT_NAME,out)
    write_new_or_identical(dest/'manifest.json',(json.dumps(manifest,indent=2)+'\n').encode())
    print(json.dumps(manifest,indent=2))
