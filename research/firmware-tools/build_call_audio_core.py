"""Build a freestanding capture module at emulator-only addresses; no FOTA image."""
import hashlib,json,subprocess,os
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
TOOLS=ROOT.parent/'kit/android-ndk-r30/toolchains/llvm/prebuilt/windows-x86_64/bin'
OUT=ROOT/'call-audio/build'
def build():
    OUT.mkdir(parents=True,exist_ok=True);src=ROOT/'call-audio'
    temp=OUT/'tmp';temp.mkdir(exist_ok=True);env=dict(os.environ,TMP=str(temp),TEMP=str(temp))
    cmd=[str(TOOLS/'clang.exe'),'--target=arm-none-eabi','-mcpu=cortex-m4','-mthumb','-mfloat-abi=soft','-Oz','-ffreestanding','-fno-builtin','-fno-stack-protector','-fno-unwind-tables','-fno-asynchronous-unwind-tables','-nostdlib','-Wall','-Wextra','-Werror','-Wl,-T,'+str(src/'test-link.ld'),str(src/'capture.c'),str(src/'hooks_azd2.c'),'-o',str(OUT/'capture-test.elf')]
    subprocess.run(cmd,check=True,env=env)
    subprocess.run([str(TOOLS/'llvm-objcopy.exe'),'-O','binary',str(OUT/'capture-test.elf'),str(OUT/'capture-test.bin')],check=True)
    nm=subprocess.check_output([str(TOOLS/'llvm-nm.exe'),'--defined-only',str(OUT/'capture-test.elf')],text=True)
    symbols={p[2]:int(p[0],16) for line in nm.splitlines() if len(p:=line.split())==3 and p[1].lower()=='t'}
    (OUT/'symbols.json').write_text(json.dumps(symbols,indent=2)+'\n')
    b=(OUT/'capture-test.bin').read_bytes()
    report=dict(status='EMULATOR_MODULE_ONLY_NOT_FLASHABLE',base='0x11000000',code_bytes=len(b),sha256=hashlib.sha256(b).hexdigest(),
        firmware_image_created=False,firmware_uploaded=False,physical_ram_reserved=False,device_hooks_installed=False,
        source_sha256={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in [src/'capture.c',src/'capture.h',src/'hooks_azd2.c',src/'test-link.ld']},
        integration_requirements=['Verified executable placement in AZD2','Exclusive RAM reservation and zero initialization','Verified PCM16 hook contracts for TX and RX','A bounded authenticated paired-device transport for start/poll/stop','Measured interrupt latency and throughput during a call'])
    (OUT/'manifest.json').write_text(json.dumps(report,indent=2)+'\n');return report
if __name__=='__main__':print(json.dumps(build(),indent=2))
