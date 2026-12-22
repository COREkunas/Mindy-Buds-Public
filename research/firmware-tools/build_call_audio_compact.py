"""Build an EXPERIMENTAL AZD2 capture candidate; never uploads firmware."""
import argparse,hashlib,json,os,struct,subprocess
from build_call_audio_core import TOOLS
from build_probe import ROOT,SOURCE_NAME,SOURCE_SHA,BASE,SIZE,SEGMENT_SIZE,SANITY_DIGITS_OFFSET,sha,crc,verify_layout_and_crcs,require
from build_sco_buffer_probe import build as r007
SRC=ROOT/'call-audio'
PROFILES={
 'R012':dict(bits=3,codec=4,samples=2048,slots=4,window=8,context=11832,state=6980,seconds=5,store=0,probe_ms=480),
 'R013':dict(bits=2,codec=5,samples=2048,slots=4,window=8,context=9528,state=4932,seconds=5,store=0,probe_ms=500),
 'R014':dict(bits=2,codec=5,samples=2048,slots=8,window=4,context=12080,state=9476,seconds=2,store=1,probe_ms=0),
 'R015':dict(bits=3,codec=6,samples=2048,slots=4,window=8,context=11840,state=6988,seconds=5,store=0,probe_ms=480,predict_quarters=2),
}
PROFILES['R016']=dict(PROFILES['R015'], continuous_token=255, session_limit_seconds=14400)
PROFILES['R017']=dict(PROFILES['R016'],slots=5,context=13488,state=8636)
PROFILES['R018']=dict(PROFILES['R017'],window=6,context=12492,probe_ms=360,prepare_required=True)
def branch(at,target,link=True):
    delta=(target&~1)-(at+4);assert delta%2==0 and -(1<<24)<=delta<(1<<24)
    v=delta&0x1ffffff;s=v>>24;i1=(v>>23)&1;i2=(v>>22)&1
    return struct.pack('<HH',0xf000|(s<<10)|((v>>12)&1023),(0xd000 if link else 0x9000)|(((~i1^s)&1)<<13)|(((~i2^s)&1)<<11)|((v>>1)&2047))
def build(profile):
    require(profile in PROFILES,'Unknown profile')
    config=PROFILES[profile];OUT=ROOT/'call-audio'/profile.lower()
    defines={'BCA_BITS':config['bits'],'BCA_CODEC':config['codec'],'BCA_WINDOW':config['window'],'BCA_CONTEXT_BYTES':config['context'],'BCA_STATE_BYTES':config['state'],'BCA_MAX_SECONDS':config['seconds'],'BCA_STORE_RAM':config['store'],'BCA_PROFILE_MAGIC':int.from_bytes(profile.encode(),'little')}
    defines['BCA_PREDICT_QUARTERS']=config.get('predict_quarters',0)
    if profile=='R018': defines['BCA_PREPARE']=1
    if profile in ('R016','R017','R018'): defines['BCA_CONTINUOUS']=1
    require(not (OUT/'deployment.json').exists(),'Do not rebuild a deployed candidate; create a new revision')
    OUT.mkdir(exist_ok=True);temp=SRC/'build/tmp';temp.mkdir(parents=True,exist_ok=True)
    env=dict(os.environ,TMP=str(temp),TEMP=str(temp))
    flags=['--target=arm-none-eabi','-mcpu=cortex-m4','-mthumb','-mfloat-abi=soft','-Oz','-flto','-DBCA_SLOTS='+str(config['slots']),'-ffreestanding','-fno-builtin','-fno-stack-protector','-fno-unwind-tables','-fno-asynchronous-unwind-tables','-nostdlib','-Wall','-Wextra','-Werror',*[f'-D{k}={v}u' for k,v in defines.items()]]
    subprocess.run([str(TOOLS/'clang.exe'),*flags,*[f'-Wl,-u,{x}' for x in ['bca_read_hook','bca_tx_ramp_hook','bca_rx_expand_hook','bca_disabled_test','bca_state_bytes','bca_context_bytes','__aeabi_memclr','__aeabi_memclr4']],'-Wl,-T,'+str(SRC/'azd2-link.ld'),'-Wl,-Map,'+str(OUT/'capture.map'),*[str(SRC/n) for n in ['capture_compact.c','hooks_azd2_compact.c','platform_azd2_compact.c']],'-o',str(OUT/'capture.elf')],env=env,check=True)
    subprocess.run([str(TOOLS/'llvm-objcopy.exe'),'-O','binary',str(OUT/'capture.elf'),str(OUT/'capture.bin')],check=True)
    nm=subprocess.check_output([str(TOOLS/'llvm-nm.exe'),'--defined-only',str(OUT/'capture.elf')],text=True)
    symbols={p[2]:int(p[0],16) for line in nm.splitlines() if len(p:=line.split())==3 and p[1].lower()=='t'}
    (OUT/'symbols.json').write_text(json.dumps(symbols,indent=2)+'\n')
    original=(ROOT/SOURCE_NAME).read_bytes();require(sha(original)==SOURCE_SHA,'Pinned source required')
    current,base_manifest=r007(original);data=bytearray(current);hunks=[]
    def patch(va,new,label):
        off=va-BASE+28;old=bytes(data[off:off+len(new)]);data[off:off+len(new)]=new
        hunks.append(dict(address=hex(va),offset=off,old_hex=old.hex(),new_hex=new.hex(),purpose=label))
    code=(OUT/'capture.bin').read_bytes();require(len(code)<=0x1134,'Code region overflow')
    pad=0x1134-len(code)
    patch(0x100a0088,code+b'\x00\xbf'*(pad//2)+b'\x00'*(pad%2),'Replace disabled audio_test implementation')
    patch(0x100a11bc,branch(0x100a11bc,symbols['bca_disabled_test'],False),'Disable original result dispatcher; own its zeroed pointer slot')
    refs=json.loads((SRC/'placement-references.json').read_text())
    require(refs['state_pointer_refs']==['0x100a11f0'],'State slot ownership changed')
    require(refs['incoming_direct_calls']==[{'at':'0x100a11de','target':'0x100a0314','kind':'bl'}],'Unexpected incoming code branch')
    for row in refs['debug_table']:
        patch(int(row['entry'],16),struct.pack('<I',symbols['bca_disabled_test']|1),'Disable '+row['name']+' test command')
    hooks=[(0x100a5150,0x1008db8c,'bca_tx_ramp_hook'),(0x100a4f3a,0x1008e2f0,'bca_rx_expand_hook'),(0x102146c8,0x10216924,'bca_read_hook')]
    for va,old,sym in hooks:
        off=va-BASE+28;require(original[off:off+4]==branch(va,old),'Unexpected original BL')
        patch(va,branch(va,symbols[sym]),sym)
    data[SANITY_DIGITS_OFFSET:SANITY_DIGITS_OFFSET+8]=f'{crc(data[28:SANITY_DIGITS_OFFSET]):08X}'.encode()
    outer=struct.pack('<I',crc(data[28:28+SEGMENT_SIZE]));data[16:20]=outer;data[SIZE-4:]=outer
    checks=verify_layout_and_crcs(data);name=f'R640XXU0AZD2-call-audio-{profile}.EXPERIMENTAL.bin';(OUT/name).write_bytes(data)
    manifest=dict(schema=1,status='EXPERIMENTAL_OFFLINE_CANDIDATE_NOT_HARDWARE_VERIFIED',source_sha256=SOURCE_SHA,output_name=name,output_sha256=sha(data),code_bytes=len(code),code_start='0x100a0088',code_limit='0x100a11bc',pointer_slot='0x20052808',profile=profile,build_config=config,slots_per_direction=config['slots'],heap_min_remaining=12288,max_seconds=config['seconds'],max_reply_bytes=496,reply_window=config['window'],codec=f"BCA_CODEC{config['codec']}_ADPCM{config['bits']}_8KHZ_FIR63",output_rate_hz=8000,samples_per_block=2048,ring_audio_ms_per_direction=config['slots']*256,source_rates_supported=[8000,16000],probe_maximum_ms=config['probe_ms'],receiver_probe_rounds=0 if config['store'] else 3,context_bytes=config['context'],modified_bytes=sum(a!=b for a,b in zip(original,data)),hunks=hunks,base_r007_hunks=base_manifest['hunks'],checks=checks,
      firmware_uploaded=False,real_audio_captured=False,nonbooting_recovery_verified=False,
      source_sha256s={n:sha((SRC/n).read_bytes()) for n in ['capture_compact.c','capture_compact.h','hooks_azd2_compact.c','platform_azd2_compact.c','azd2-link.ld']},
      remaining_hardware_checks=['Boot and CAPS with verified stock recovery path','CAPS timer advance versus host monotonic time','Heap reserve and both PCM formats','Transport throughput and call quality under SCO','Physical stereo sample verification'])
    manifest['predictor_quarters']=config.get('predict_quarters',0)
    manifest['codec_wire_contract']='Independent PCM16LE + step index + zero header, LSB-first codes; codec 6 adds clamped half-slope forecast, predictor histories reset per block'
    (OUT/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n');print(json.dumps({k:manifest[k] for k in ['status','output_sha256','code_bytes','modified_bytes','checks']},indent=2))
    return manifest
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('profile',choices=PROFILES);build(p.parse_args().profile)
