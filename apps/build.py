"""Offline builds using installed JDK/Android SDK and pinned local dependencies."""
from pathlib import Path
import argparse, hashlib, json, os, shutil, subprocess, sys, uuid, zipfile

ROOT = Path(__file__).resolve().parent
JDK = Path(os.environ.get('BUDS_JDK', os.environ.get('JAVA_HOME', 'jdk')))
SDK = Path(os.environ.get('ANDROID_SDK_ROOT', str(Path.home() / 'AppData/Local/Android/Sdk')))
BT = SDK / 'android-37.0'
ANDROID = SDK / 'android-36/android.jar'
LIBS = sorted((ROOT / 'libs').glob('*.jar'))
JSON_JAR = ROOT / 'desktop/libs/json-20240303.jar'

def run(args, **kwargs):
    subprocess.run([str(a) for a in args], check=True, cwd=ROOT, **kwargs)

def javac(sources, target, extra=()):
    target.mkdir(parents=True, exist_ok=True)
    cp = os.pathsep.join(str(p) for p in [*LIBS, *extra])
    # javac argument files keep Windows command length independent of source count.
    args = target.parent / (target.name + '-javac.args')
    def quote(x): return '"' + str(x).replace('\\', '/') + '"'
    args.write_text('\n'.join(['--release', '8', '-encoding', 'UTF-8', '-cp', quote(cp), '-d', quote(target), *map(quote, sources)]), encoding='utf-8')
    run([JDK / 'bin/javac.exe', '@' + str(args)])

def jar(classes, output, main=None):
    with zipfile.ZipFile(output, 'w', zipfile.ZIP_DEFLATED) as z:
        manifest = 'Manifest-Version: 1.0\r\n' + (f'Main-Class: {main}\r\n' if main else '') + '\r\n'
        z.writestr('META-INF/MANIFEST.MF', manifest)
        for p in classes.rglob('*.class'): z.write(p, p.relative_to(classes).as_posix())

def android(shared, work):
    javac(shared + sorted((ROOT / 'android/src').rglob('*.java')), work / 'android-classes', [ANDROID])
    app_jar = work / 'android.jar'; jar(work / 'android-classes', app_jar)
    dex = work / 'dex'; dex.mkdir()
    run([JDK / 'bin/java.exe', '-cp', BT / 'lib/d8.jar', 'com.android.tools.r8.D8', '--lib', ANDROID, '--min-api', '31', '--output', dex, app_jar, *LIBS])
    resources = work / 'resources.zip'
    run([BT / 'aapt2.exe', 'compile', '--dir', ROOT / 'android/res', '-o', resources])
    unsigned = work / 'unsigned.apk'
    run([BT / 'aapt2.exe', 'link', '-I', ANDROID, '--manifest', ROOT / 'android/AndroidManifest.xml', resources, '-o', unsigned])
    with zipfile.ZipFile(unsigned, 'a', zipfile.ZIP_DEFLATED) as z:
        for p in dex.glob('classes*.dex'): z.write(p, p.name)
        firmware = ROOT.parent / "research/call-audio/r018/R640XXU0AZD2-call-audio-R018.EXPERIMENTAL.bin"
        payload = firmware.read_bytes()
        if hashlib.sha256(payload).hexdigest() != "d3041cfff7559f47404de8f572d1b844e2e1d90faa57ca60afb5258b3b49d381":
            raise ValueError("Unexpected R018 package")
        z.writestr("assets/r018.bin",payload)
        stock = (ROOT.parent / "research/FOTA_R640XXU0AZD2.bin").read_bytes()
        if hashlib.sha256(stock).hexdigest() != "b91289cd445449485087aa380559eea167e5c0009ecdb912139d11212e02749f":
            raise ValueError("Unexpected Samsung AZD2 package")
        z.writestr("assets/stock-azd2.bin",stock)
        for p in (ROOT / 'libs').glob('*.txt'): z.write(p, 'assets/licenses/' + p.name)
    aligned = work / 'aligned.apk'; run([BT / 'zipalign.exe', '-f', '4', unsigned, aligned])
    key = Path(os.environ['BUDS_SIGNING_KEY'])
    if not key.is_file(): raise RuntimeError('Missing development key')
    apk = ROOT / 'releases/MindyBuds-0.2.22-dev.apk'
    run([JDK / 'bin/java.exe', '-jar', BT / 'lib/apksigner.jar', 'sign', '--ks', key, '--ks-key-alias', 'mindybuds-development', '--ks-pass', 'env:BUDS_SIGNING_PASSWORD', '--key-pass', 'env:BUDS_SIGNING_PASSWORD', '--out', apk, aligned])
    run([JDK / 'bin/java.exe', '-jar', BT / 'lib/apksigner.jar', 'verify', '--verbose', apk])
    artifact(apk, 'android', work)

def desktop(shared, work):
    javac(shared + sorted((ROOT / 'desktop/src').rglob('*.java')), work / 'desktop-classes', [JSON_JAR])
    package = work / 'package'; package.mkdir()
    jar(work / 'desktop-classes', package / 'MindyBuds.jar', 'lt.mindylab.buds.DesktopMain')
    for lib in [*LIBS, JSON_JAR]: shutil.copy2(lib, package / lib.name)
    helpers = package / 'support'; helpers.mkdir()
    shutil.copy2(ROOT / 'desktop/dpapi.ps1', helpers / 'dpapi.ps1')
    for name in ['BudsTransport.cs', 'Get-BudsDashboardName.ps1']:
        shutil.copy2(ROOT.parent / 'research/cli' / name, helpers / name)
    licenses = package / 'licenses'; licenses.mkdir()
    for p in (ROOT / 'libs').glob('*.txt'): shutil.copy2(p, licenses / p.name)
    output = work / 'image'; output.mkdir()
    run([JDK / 'bin/jpackage.exe', '--type', 'app-image', '--name', 'MindyBuds', '--app-version', '0.1.0', '--vendor', 'MindyLab', '--input', package,
         '--main-jar', 'MindyBuds.jar', '--main-class', 'lt.mindylab.buds.DesktopMain', '--dest', output,
         '--java-options', '-Dbuds.support=$APPDIR/support', '--add-modules', 'java.base,java.desktop,java.logging,java.naming,jdk.crypto.ec,jdk.unsupported'])
    # Every release has a unique folder, so a running application is never replaced.
    target = ROOT / 'releases' / ('MindyBuds-Windows-' + work.name[:8])
    shutil.copytree(output / 'MindyBuds', target)
    artifact(target / 'MindyBuds.exe', 'windows', work)
    (ROOT / 'releases/windows-latest.json').write_text(json.dumps({'folder': str(target), 'exe': str(target / 'MindyBuds.exe')}, indent=2), encoding='utf-8')

def artifact(path, platform, work):
    report = {'platform': platform, 'file': str(path), 'bytes': path.stat().st_size, 'sha256': hashlib.sha256(path.read_bytes()).hexdigest(), 'build': str(work), 'deviceTested': False}
    (ROOT / f'releases/{platform}-build.json').write_text(json.dumps(report, indent=2), encoding='utf-8'); print(json.dumps(report))

def main():
    parser = argparse.ArgumentParser(); parser.add_argument('--test', action='store_true'); parser.add_argument('--android', action='store_true'); parser.add_argument('--desktop', action='store_true'); parser.add_argument('--desktop-test', action='store_true')
    for folder in ('test-results', 'releases'): (ROOT / folder).mkdir(exist_ok=True)
    args = parser.parse_args(); work = ROOT / 'build' / str(uuid.uuid4()); work.mkdir(parents=True)
    shared = sorted((ROOT / 'shared/src').rglob('*.java'))
    if args.test:
        javac(shared + sorted((ROOT / 'shared/test').rglob('*.java')), work / 'tests', [JSON_JAR])
        cp = os.pathsep.join(map(str, [work / 'tests', JSON_JAR, *LIBS]))
        result = subprocess.run([str(JDK / 'bin/java.exe'), '-Dfile.encoding=UTF-8', '-Dsun.stdout.encoding=UTF-8', '-Dsun.stderr.encoding=UTF-8', '-cp', cp, 'lt.mindylab.buds.CoreTests', str(work / 'test-data')], cwd=ROOT, capture_output=True, text=True, encoding='utf-8')
        print(result.stdout, end=''); print(result.stderr, end='', file=sys.stderr)
        report = {'exitCode': result.returncode, 'stdout': result.stdout, 'stderr': result.stderr, 'work': str(work)}
        (ROOT / 'test-results/core-latest.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
        if result.returncode: raise SystemExit(result.returncode)
    if args.android: android(shared, work)
    if args.desktop: desktop(shared, work)
    if args.desktop_test:
        javac(shared + sorted((ROOT / 'desktop/src').rglob('*.java')) + sorted((ROOT / 'desktop/test').rglob('*.java')), work / 'desktop-tests', [JSON_JAR])
        cp = os.pathsep.join(map(str, [work / 'desktop-tests', JSON_JAR, *LIBS]))
        result = subprocess.run([str(JDK / 'bin/java.exe'), '-Dfile.encoding=UTF-8', '-Dsun.stdout.encoding=UTF-8', '-Dsun.stderr.encoding=UTF-8', '-cp', cp, 'lt.mindylab.buds.DesktopSmoke', str(work / 'vault-test'), str(ROOT / 'desktop/dpapi.ps1')], cwd=ROOT, capture_output=True, text=True, encoding='utf-8', timeout=45)
        print(result.stdout, end=''); print(result.stderr, end='', file=sys.stderr)
        (ROOT / 'test-results/desktop-vault.json').write_text(json.dumps({'exitCode': result.returncode, 'stdout': result.stdout, 'stderr': result.stderr, 'syntheticDataOnly': True}, indent=2), encoding='utf-8')
        if result.returncode: raise SystemExit(result.returncode)

if __name__ == '__main__': main()
