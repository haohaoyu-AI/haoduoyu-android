"""Run isolated native module tests with bounded execution and exact source receipts."""
from pathlib import Path
from datetime import datetime, timezone
import argparse
import hashlib
import json
import shutil
import subprocess
import time
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
VERIFY = ROOT / 'native-app/verification'
ANDROID = ROOT / 'native-app/android'

def inputs():
    files = list((ANDROID / 'app/src').rglob('*'))
    files += [ANDROID / 'app/build.gradle', ANDROID / 'build.gradle',
              VERIFY / 'jvm-tests/build.gradle', VERIFY / 'jvm-tests/run-verification.ps1']
    return {str(p.relative_to(ROOT)).replace('\\','/'): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in sorted(set(files)) if p.is_file()}

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--filter',default='')
    parser.add_argument('--task',choices=['moduleTest','nativeUiTest','preview3NativeTest'],default='moduleTest')
    parser.add_argument('--name',default='modules-preview2')
    args=parser.parse_args()
    if not args.name.replace('-','').isalnum(): raise SystemExit('Invalid result name')
    folder=VERIFY/'results'/args.name
    folder.mkdir(parents=True,exist_ok=True)
    before=inputs(); started=time.time()
    command=['powershell','-NoProfile','-ExecutionPolicy','Bypass','-File',str(VERIFY/'jvm-tests/run-verification.ps1'),'-Task',args.task,'-Offline']
    if args.filter: command += ['-TestFilter',args.filter]
    timed_out=False
    with (folder/'output.txt').open('wb') as log:
        process=subprocess.Popen(command,cwd=ROOT,stdout=log,stderr=subprocess.STDOUT)
        try: code=process.wait(timeout=480)
        except subprocess.TimeoutExpired:
            timed_out=True
            subprocess.run(['taskkill','/PID',str(process.pid),'/T','/F'],stdout=log,stderr=log,check=False)
            code=process.wait(timeout=20)
    after=inputs(); suites=[]
    for path in (VERIFY/('jvm-tests/build/test-results/'+args.task)).glob('TEST-*.xml'):
        if path.stat().st_mtime < started-2: continue
        tree=ET.parse(path).getroot()
        suites.append({k:tree.attrib.get(k) for k in ('name','tests','failures','errors','skipped','time')})
        shutil.copy2(path,folder/path.name)
    result={'started_utc':datetime.fromtimestamp(started,timezone.utc).isoformat(),
            'finished_utc':datetime.now(timezone.utc).isoformat(),'exit_code':code,
            'timed_out':timed_out,'task':args.task,'filter':args.filter,'source_inputs_stable_during_run':before==after,
            'source_sha256':before,'source_after_sha256':after,'suites':suites,
            'tests':sum(int(s['tests'] or 0) for s in suites),
            'failures':sum(int(s['failures'] or 0)+int(s['errors'] or 0) for s in suites),
            'production_data_used':False,'device_installation_performed':False}
    (folder/'result.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n',encoding='utf8')
    print(json.dumps({k:v for k,v in result.items() if k not in ('source_sha256','source_after_sha256')},ensure_ascii=True))
    raise SystemExit(code if before==after else 2)

if __name__=='__main__': main()
