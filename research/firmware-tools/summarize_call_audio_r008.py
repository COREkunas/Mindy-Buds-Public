"""Write evidence/status for the prepared candidate, without any device action."""
import json,hashlib,wave
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1];repo=ROOT.parent;src=ROOT/'call-audio';out=src/'r008'
if (out/'deployment.json').exists():
    raise SystemExit('R008 has a deployment record. This preparation-only script must not overwrite live status or runbooks.')
def read(p):return json.loads(p.read_text(encoding='utf-8-sig'))
def write(p,value):p.write_text(json.dumps(value,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
def sha(p):return hashlib.sha256(p.read_bytes()).hexdigest()
m=read(out/'manifest.json');v=read(out/'verification.json');assert v['passed'] and v['tests']==10
tests=read(repo/'apps/test-results/core-latest.json');assert tests['exitCode']==0 and 'TOTAL 41 tests passed' in tests['stdout']
pc=Path(tests['work'])/'test-data/r008-stream/call.wav';phone=out/'android-synthetic-verification/call.wav'
assert pc.is_file() and phone.is_file() and sha(pc)==sha(phone)
with wave.open(str(phone),'rb') as w:audio=dict(rate=w.getframerate(),channels=w.getnchannels(),frames=w.getnframes(),sample_width=w.getsampwidth())
write(out/'cross-platform-verification.json',dict(source='SYNTHETIC data from the compiled R008 module; no device audio',firmware_sha256=m['output_sha256'],wav_sha256=sha(phone),pc_wav=str(pc),android_pulled_wav=str(phone),android_app_version='0.2.5',**audio))
status=dict(status='R008_EXPERIMENTAL_CANDIDATE_PREPARED_NOT_FLASHED',offline_candidate_ready=True,ready_for_call_recording_test=False,
 firmware_image=str(out/m['output_name']),firmware_sha256=m['output_sha256'],firmware_uploaded=False,installed_firmware='R007',
 actual_call_audio_obtained=False,code_bytes=m['code_bytes'],reclaimed_flash=['0x100a0088','0x100a11bc'],disabled_test_commands=33,
 ram_strategy='Retained native multi_heap allocation, 5876 bytes; START checks 12288+32 bytes remain under TwaMem lock',physical_ram_allocation_verified=False,
 transport_implemented=True,hardware_transport_verified=False,timer_bound=True,hardware_timer_verified=False,android_installed='0.2.5',
 tests=dict(arm_core=6,arm_hooks=5,arm_candidate=10,shared_java=41),
 next_steps=['Connect earbuds to PC and install exact R008 candidate with existing fresh same-connection preflight','Run Get-BudsCaptureCapabilities.ps1; R007 descriptor tags alone do not prove R008 boot','If CAPS/timer/RAM pass, connect to phone and run Invoke-BudsCallRecording.ps1','Only after CAPTURE READY, place controlled call; verify both voices and playback quality'],
 limits=['First capture 1..5 seconds, 4 ring slots per direction','HFP non-null codec path only; LE/codec-null path is unsupported','Native timer ROM, TX ramp, radio and scheduler were not fully emulated','SCO Bluetooth throughput, hook latency and both voice quality remain unmeasured','12 KiB headroom is checked at allocation time; it is not a permanent reservation','Recovery from a nonbooting earbud remains unverified'])
write(src/'implementation-status.json',status)
release=read(repo/'apps/releases/android-build.json');assert release['sha256']==sha(Path(release['file']))
write(repo/'apps/releases/source-manifest-0.2.5.json',dict(version='0.2.5',android=release,installed_on='YOUR_PHONE_SERIAL',installed_versionCode=7,
 source_sha256={str(p.relative_to(repo)):sha(p) for folder in ['apps/shared/src','apps/android/src'] for p in (repo/folder).rglob('*.java')},
 tests=41,synthetic_phone_conversion_verified=True,live_capture_verified=False,firmware_candidate_sha256=m['output_sha256']))
profile=read(ROOT/'device-profile.json');profile['installed_android_app_version']='0.2.5';profile['installed_app_version']='0.2.5';profile['prepared_capture_candidate']=(out/'manifest.json').relative_to(repo).as_posix();profile['prepared_capture_candidate_installed']=False
write(ROOT/'device-profile.json',profile)
# The initial data window lacks the terminator used by the dispatcher. Keep the
# observation as an unresolved static-map detail rather than claim a full table.
table=read(src/'property-table.json');table['entries']=table['entries'][:4];table['complete_runtime_table_verified']=False
table['note']='Initial copy contains three entries then FFFF, while the dispatcher searches until 1100. Runtime registration not traced. R008 intercepts its exact range before this scan; no table is edited.'
write(src/'property-table.json',table)
(src/'README.txt').write_text('''Buds4 Pro — R008 skambučio garso kandidatas

R008 PARUOŠTA, BET AUSINĖSE DAR NEĮKELTA. Įdiegta firmware lieka R007.
Tikro skambučio įrašo nėra. Visos šio katalogo patikros WAV yra sintetinės.
Pataisa: r008/R640XXU0AZD2-call-audio-R008.EXPERIMENTAL.bin.
Išsamus bandymo planas: r008/RUN-FIRST.txt; kontrolinės sumos: r008/manifest.json.

ĮGYVENDINTA R008
- 2894 baitai naujo ARM kodo vietoje 4404 baitų audio_test komandų srities
  0x100a0088..0x100a11bc. Visos 33 testų lentelės komandos nukreiptos į
  išjungtą atsakymą. Originalus audio_test rezultatų įėjimas 0x100a11bc
  taip pat išjungtas. Gamyklinė kalibravimo sritis nuo 0x100a11f8 išsaugota.
- BSS žodis 0x20052808, priklausęs tik tam rezultatų įėjimui, saugo naują
  būsenos rodyklę. Jo nulininimą atlieka esamas firmware startas.
- START iš esamo 30 KiB TwaMem heap skiria 5876 baitus. Naudojamas tikras
  native heap užraktas ir multi_heap_malloc, kuris gali grąžinti NULL.
  Prieš skyrimą tikrinama, kad liktų bent 12 KiB ir paskirstymo atsarga.
  Nepakankant RAM, START grąžina klaidą. Audio pool ir stack ribos nekeičiamos.
  Blokas laikomas iki perkrovimo: nėra atlaisvintos atminties naudojimo rizikos
  pertrauktame garso callback. Tai nesuteikia visos sistemos OOM garantijos.
- TX kopijuojamas po 0x1008db8c rampos (BL 0x100a5150); RX prieš
  0x1008e2f0 PCM16 išplėtimą (BL 0x100a4f3a). Originalios funkcijos išlieka.
  Formatų ir dažnių patikra; nepalaikomas formatas užbaigia įrašymo sesiją.
- Naujas READ komandų įėjimas ties BL 0x102146c8. 7F30=CAPS, 7F31=START,
  7F32=POLL, 7F33=STOP. Kitos komandos perduodamos originaliam handler.
  Native 0x1021a844 siunčia į tą patį portą/adresą kaip užklausa.
- Atsakymas iki 960 baitų: 16 baitų valdymas + 944 BCA srauto baitai.
  BCA paketas gali persikelti per kelis atsakymus; vieno baito TLV nenaudojamas.
  Sesijos ID, savininko port/adresas, ACK ir pakartojimo cache, CRC bei
  mėginių numeracija. Po ryšio nutrūkimo naujas START gali pakeisti sustabdytą
  apleistą sesiją pasibaigus 2 s lease. Jokio automatinio START.
- 1..5 s riba; nepollinus 1 s kopijavimas sustabdomas prieš kitą garso kopiją.
  Keturios eilės vietos krypčiai (60 ms ties 16 kHz). Praradimai apskaitomi.
- Bendras laikas naudoja native 0x1033e3d8 laikrodį ir 0x1033dce8 keitiklį.
  Laikrodžio skirtumas skaičiuojamas prieš konvertavimą, kad apimtų wrap.
  Imtuvas privalomai palygina CAPS laiko eigą su savo monotonišku laikrodžiu.

IMTUVAS IR PERKLAUSA
Android 0.2.5 įdiegta telefone. Kūrėjo capture-r008 režimas laukia iki 90 s
skambučio per Buds SCO, renka 5 s, sudaro 16 kHz stereo WAV ir įrašo į
Mindy Buds biblioteką. Kairė — vietinis balsas, dešinė — pašnekovas.
Yra ir abiejų kanalų originalaus dažnio WAV bei praradimų ataskaita.
PC valdymas: ../cli/Invoke-BudsCallRecording.ps1; failai parsisiunčiami ADB.
Pasibaigus sėkmingam bandymui: Mindy Buds → Įrašai →
Buds skambučio bandymas R008 → Klausyti. Nepilna sesija sėkme nežymima.
Forge perdavimas lieka atskiras vartotojo veiksmas.

ĮRODYMAI IR RIBOS
6 ARM branduolio, 5 ABI adapterių, 10 kandidato ir 41 bendro Java kodo testas.
Kandidato testai vykdo tikrus flash adresus, stock RX, stock heap paskirstytoją
ir originalų komandų dispatcher. Radijas, timer ROM, mutex ir TX rampa imituoti.
Sintetinis kandidato srautas per SMEP imtuvą PC ir failo imtuvą telefone duoda
identišką stereo WAV. Tai NĖRA tikro Bluetooth garso eksporto patikra.
Statinis nuorodų auditas nėra visos firmware ar ROM formalus saugumo įrodymas.
Radio pralaidumas, kopijavimo delsa ir skambučio kokybė dar nepatikrinti.
Padengtas HFP non-null codec kelias. LE/codec-null ir visų programėlių
skambučiai nepalaikomi. Neužsikraunančios ausinės atkūrimas nepatvirtintas.

ANKSTESNIS PROTOTIPAS
build/capture-test.bin tebėra emuliatoriui skirtas modulis adresu 0x11000000;
jo NEGALIMA flashinti. Jis naudoja 8 eilės vietas ir 8604 baitų būseną.
R008 yra atskiras linker/platform variantas su 4 vietomis ir 4348 baitų
garso būsena, įeinančia į bendrą 5876 baitų kontekstą.
''',encoding='utf-8')
(out/'RUN-FIRST.txt').write_text('''R008 — paruoštas 5 sekundžių bandymas, dar NEĮKELTAS

Tęsti iš projekto katalogo PowerShell. Visi diegimo ir gaudymo veiksmai
yra atskiri; vien tik build/test nė vieno jų neatlieka.

1. Ausinės prijungtos prie PC. Offline atvaizdo patikra:
   research/cli/Invoke-BudsFirmware.ps1 -Image research/call-audio/r008/R640XXU0AZD2-call-audio-R008.EXPERIMENTAL.bin
2. Įkėlimui ta pati komanda su -Install -PostTransferObserveSeconds 35.
   Esamas įrankis tikrina abiejų ausinių AZD2, susiejimą ir bent 30% bateriją
   tame pačiame ryšyje. R008 tikslus SHA ir FOTA lentelė įtraukti į allowlist.
   Tai eksperimentinė pataisa; nebootinančio įrenginio recovery neįrodytas.
3. Po sėkmingo FOTA užbaigimo, dar prijungus prie PC:
   research/cli/Get-BudsCaptureCapabilities.ps1 -OutputPath research/call-audio/r008/live-caps.json
   Turi būti R008, timer_verified=true, context_bytes=5876.
   Mažas heap_free_bytes reiškia, kad START gali atsisakyti įrašyti.
   Vien R007 7F28..7F2A žymos naujo kodo paleidimo neįrodo.
4. Prijungti ausines prie telefono, USB palikti. PC:
   research/cli/Invoke-BudsCallRecording.ps1
   Tik po CAPTURE READY pradėti sutartą skambutį; abiem kalbėti trumpai.
   Programa pati atpažįsta Buds SCO ir renka iki 5 s. LE maršrutas netinka.
5. Sėkmė — abu ne tušti kanalai, du END, tinkamos CRC, išsaugotas WAV ir
   vartotojo patvirtinimas, kad girdisi abu balsai bei skambutis nesutriko.
   Įrašas telefone bibliotekoje, PC failai research/call-audio/device-captures.
   Praradimų atveju call-partial.wav aiškiai žymimas kaip su garso tarpais.

Atkūrimas, JEIGU AUSINĖS TEBEUŽSĮKRAUNA ir atsiliepia:
   research/cli/Invoke-BudsFirmware.ps1 -Image research/FOTA_R640XXU0AZD2.bin -Install
Taip pat galima grįžti į anksčiau patikrintą R007. Tai nėra garantuotas
atkūrimas po nepasileidžiančio atvaizdo. Šiame etape R008 neflashinta.
''',encoding='utf-8')
print(json.dumps(dict(status=status['status'],firmware_sha256=m['output_sha256'],wav_sha256=sha(phone),tests=62,android_installed='0.2.5'),indent=2))
