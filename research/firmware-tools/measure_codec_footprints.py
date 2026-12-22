"""Offline relocatable ARM encoder footprint estimates from pinned public code.

No firmware image is produced. Unresolved libc/math/compiler helpers are listed;
their ROM and stack costs are excluded. This is a lower bound, not deployment.
"""
import hashlib,json,os,subprocess
from pathlib import Path
from build_call_audio_core import TOOLS
ROOT=Path(__file__).resolve().parents[1]
OUT=ROOT/'call-audio/overnight-20261112/codec-footprints'
SRC=ROOT/'tools/codec-sources'

def run(args):
    r=subprocess.run(list(map(str,args)),capture_output=True,text=True,encoding='utf-8',errors='replace',env=dict(os.environ,TMP=str(OUT),TEMP=str(OUT)))
    if r.returncode:raise RuntimeError(r.stdout+r.stderr)
    return r.stdout

def main():
    OUT.mkdir(exist_ok=True)
    shim=OUT/'headers';shim.mkdir(exist_ok=True)
    (shim/'stdlib.h').write_text('int abs(int);\nlong labs(long);\n')
    (shim/'string.h').write_text('#include <stddef.h>\nvoid *memcpy(void *,const void *,size_t);\nvoid *memmove(void *,const void *,size_t);\nvoid *memset(void *,int,size_t);\n')
    g=SRC/'g7xx/codec-g7xx-2ebdfe0c76670c6f887542fd4c291afbab988cdc/src'
    lc=SRC/'lc3/liblc3-f9c127fd35975a0494b9e187589501ee984dc4b6'
    (OUT/'g726-wrapper.c').write_text('#include "g72x.h"\nunsigned bench_size(void){return sizeof(struct g72x_state);}\nvoid bench_init(void *p){g72x_init_state(p);}\nint bench_encode(int s,void *p){return g723_24_encoder(s,AUDIO_ENCODING_LINEAR,p);}\n')
    (OUT/'lc3-wrapper.c').write_text('#include "lc3.h"\nunsigned bench_size(void){return sizeof(lc3_encoder_mem_16k_t);}\nvoid *bench_init(void *p){return lc3_setup_encoder(10000,16000,16000,p);}\nint bench_encode(lc3_encoder_t s,const void *p,void *out){return lc3_encode(s,LC3_PCM_FORMAT_S16,p,1,20,out);}\n')
    cases=[('g726-24',[OUT/'g726-wrapper.c',g/'g72x.c',g/'g723_24.c',g/'g711.c'],['-I'+str(g)],[]),
           ('lc3-16',[OUT/'lc3-wrapper.c',*sorted((lc/'src').glob('*.c'))],['-I'+str(lc/'include'),'-I'+str(lc/'src'),'-I'+str(lc/'wasm')],['-DLC3_PLUS=0','-DLC3_PLUS_HR=0','-ffast-math','-mfpu=fpv4-sp-d16','-mfloat-abi=softfp'])]
    report=dict(scope='ARM Cortex-M4 relocatable encoder code size lower bounds; no firmware integration or device CPU measurement',compiler=run([TOOLS/'clang.exe','--version']).splitlines()[0],results=[])
    for name,files,includes,extra in cases:
        target=OUT/(name+'.o')
        flags=['--target=arm-none-eabi','-mcpu=cortex-m4','-mthumb','-mfloat-abi=soft','-Oz','-flto','-ffreestanding','-ffunction-sections','-fdata-sections','-fno-unwind-tables','-fno-asynchronous-unwind-tables','-nostdlib','-I'+str(shim),*includes,*extra]
        args=[TOOLS/'clang.exe',*flags,'-Wl,-r,--gc-sections,-u,bench_size,-u,bench_init,-u,bench_encode',*files,'-o',target]
        try:
            run(args)
            sizes=run([TOOLS/'llvm-size.exe','-A',target]);undefined=run([TOOLS/'llvm-nm.exe','--undefined-only',target]);dis=run([TOOLS/'llvm-objdump.exe','-d',target])
            (OUT/(name+'-sections.txt')).write_text(sizes);(OUT/(name+'-undefined.txt')).write_text(undefined);(OUT/(name+'-disassembly.txt')).write_text(dis)
            sections=[]
            for line in sizes.splitlines():
                p=line.split()
                if len(p)>=3 and p[0].startswith('.') and p[1].isdigit():sections.append(dict(name=p[0],bytes=int(p[1])))
            code=sum(x['bytes'] for x in sections if x['name'].startswith(('.text','.rodata','.data')))
            row=dict(codec=name,rom_lower_bound_bytes=code,reviewed_total_patch_region_bytes=4404,sections=sections,
                unresolved_helpers=undefined.strip().splitlines(),command=list(map(str,args)),sources={str(p):hashlib.sha256(p.read_bytes()).hexdigest() for p in files},
                excludes=['missing helper implementations','runtime stack','Bluetooth transport','FIR/downsampling','recording buffers','firmware ABI and scheduling'])
            report['results'].append(row);print(name,code,'bytes',undefined.strip(),flush=True)
        except Exception as e:
            report['results'].append(dict(codec=name,error=str(e)));print(name,'ERROR',str(e)[-2000:],flush=True)
    (OUT/'report.json').write_text(json.dumps(report,indent=2)+'\n')

if __name__=='__main__':main()
