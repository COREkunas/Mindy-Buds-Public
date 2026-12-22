"""Pinned firmware storage evidence and explicitly hypothetical capacity math."""
import hashlib,json,math
from pathlib import Path
from build_probe import ROOT,SOURCE_NAME,SOURCE_SHA
from build_call_audio_compact import PROFILES
OUT=ROOT/'call-audio/overnight-20261112'

def main():
    image=(ROOT/SOURCE_NAME).read_bytes();assert hashlib.sha256(image).hexdigest()==SOURCE_SHA
    facts=[]
    for text in (b'CHIP=best1702',b'FLASH_SIZE=0x2000000',b'OTA_CODE_OFFSET=0x20000',b'OTA_REMAP_OFFSET=0xf00000'):
        offsets=[];at=0
        while (at:=image.find(text,at))>=0:offsets.append(hex(at));at+=len(text)
        assert offsets,text;facts.append(dict(string=text.decode(),file_offsets=offsets))
    occupied=[
      dict(name='OTA boot information',address='0x30018000',bytes=4096,evidence='embedded exact build configuration'),
      dict(name='Active log-dump registration',address='0x31fd2000',bytes=61440,evidence='logdump-init.asm 0x100d7364,0x100d737c,0x100d738a..0x100d7390; native module 7; end 0x31fe1000'),
      dict(name='OTA upgrade log',address='0x31fe8000',bytes=4096,evidence='storage-init-prefix.asm 0x100a32ea..0x100a32f6'),
      dict(name='Custom parameter',address='0x31fe9000',bytes=4096,evidence='storage-init-prefix.asm 0x100a3312..0x100a331c'),
      dict(name='User data',address='0x31fea000',bytes=16384,evidence='storage-init-prefix.asm 0x100a332c..0x100a3336. Startup prints 0x4000; embedded USER_SEC_SIZE reports 0x2000, so smaller number must not be treated as free space.'),
      dict(name='Audio data',address='0x31fee000',bytes=65536,evidence='storage-init-prefix.asm 0x100a333a..0x100a3344'),
      dict(name='Factory data',address='0x31fff000',bytes=4096,evidence='storage-init.asm startup section logging')]
    modes=[]
    for name,bits,samples in [('R011',4,1024),('R012/R015',3,2048),('R013/R014',2,2048)]:
        block=48+4+math.ceil((samples-1)*bits/8)
        def size(n):
            count=n*8000;full,part=divmod(count,samples)
            return 2*(full*block+(48+4+math.ceil((part-1)*bits/8) if part else 0)+48)
        capacities=[]
        for available in (65536,1048576,8388608):
            seconds=0
            while size(seconds+1)<=available:seconds+=1
            capacities.append(dict(hypothetical_verified_free_bytes=available,whole_seconds=seconds,minutes=round(seconds/60,2)))
        modes.append(dict(profile=name,bits=bits,rate=8000,bca_block_bytes=block,ten_minute_two_direction_bytes=size(600),hypothetical_capacities=capacities))
    report=dict(status='TWO_SECOND_VOLATILE_RAM_CANDIDATE_ONLY; PERSISTENT_FLASH_NOT_IMPLEMENTED',source_sha256=SOURCE_SHA,
       no_hardware_access=True,configuration_strings=facts,configured_flash_bytes=33554432,
       configured_flash_is_not_confirmed_free_space=True,known_owned_ranges=occupied,
       zero_length_symbols=[dict(name=n,address='0x31e20000',bytes=0) for n in ['__coredump_section_start','__log_dump_start','__crash_dump_start']],
       zero_length_warning='These linker symbols print zero length; another active log-dump registration owns a different 60 KiB region. Neither zero length nor absence of a region in this table proves that flash is free.',
       ram_candidate=dict(profile='R014',**PROFILES['R014'],required_first_heap_free=12080+12288+32,recording_seconds=2,exact_BCA_bytes_for_two_full_channels=8928,
          retention='No PCM payload is sent during arming/recording. Explicit later download, same paired host/session. ARM simulation retained data through 8 hours of modeled timer advance and a changed RFCOMM port.',
          unsupported=['power loss','earbud reboot','firmware update','persistent flash','minutes-long conversations','TWS primary-role handover during capture']),
       capacity_math=modes,
       blockers=['No exclusive erasable flash partition verified and no complete physical flash backup',
         'OTA/remapping, settings, diagnostic and audio writers must be mapped before allocating persistent space',
         'Native flash API registration/write/erase ABI, async completion and call-time latency are not verified',
         'Erase geometry, wear/endurance, power-loss journal and recovery need validation',
         'A 32 MiB configuration cannot be advertised as 32 MiB available for recordings'],
       native_codec_findings=dict(lc3='Encoder strings/functions exist, including CP/M55 initialization. No safe callable ABI, scratch-memory ownership or concurrent SCO execution proven.',
          opus='app_ai_set_opus_in_overlay label resolves to a flag write at 0x100d01c0, not an identified usable encoder entry point.'),
       recovery='R011 OTA deployment/boot is verified; recovery from a nonbooting earbud is still unverified.')
    (OUT/'storage-feasibility.json').write_text(json.dumps(report,indent=2)+'\n')
    print(json.dumps(dict(ram_seconds=2,context_bytes=12080,first_heap_required=24400,persistent_free_bytes_verified=0,capacity_math=modes),indent=2))

if __name__=='__main__':main()
