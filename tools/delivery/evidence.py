#!/usr/bin/env python3
"""Collect only named build reports and test counters. Raw daemon logs, workspaces and XML never enter delivery."""
import argparse
import json
import hashlib
import os
import re
import shutil
from pathlib import Path
import xml.etree.ElementTree as ET

ROOT=Path(__file__).resolve().parents[2]
CHECKS=ROOT/'dist/checks'
RECORD=CHECKS/'evidence'
DEFAULT=ROOT/'.research/logs'
# Explicit selection. None of these are phone logs or provider recordings.
NAMES="""
typecheck4 build63 full-node-5 test64 test58 translated59 python-tests1
bench-uds-rtt-2 bench-codegraph-1 bench-m4-token-suite-1
bench-cdp-step-1 bench-cdp-step-2 bench-cdp-step-3
m4pack3 repack1 inventory1 seeds2 platform1 pr-smoke3 proot16-3 upstream1 arm-media
prewarm-extract1 join-test2 voice2 master1 mesh1 web1
""".split()
# Reject credentials even when the test used a local placeholder.
PRIVATE=re.compile(
    r'-----BEGIN [^-\n]*PRIVATE KEY-----|(?<![\w-])(?:gh[opusr]_[a-zA-Z0-9]{20,}|'
    r'github_pat_\w{24,}|AKIA[A-Z0-9]{16}|sk-(?:proj-)?[A-Za-z0-9_-]{19,}|'
    r'ya29\.[\w-]{20,}|[a-zA-Z0-9_-]{14,}\.[a-zA-Z0-9_-]{15,}\.[a-zA-Z0-9_-]{20,})(?![\w-])|'
    r'(?i:https?://[^/\s:@]+:[^\s/@]+@|bearer\s+[a-z0-9._=-]{12,}|'
    r'\b(?:private_key|access_token|refresh_token|password|api[_-]?key)\b["\x27 ]*[:=]\s*["\x27][\w+=./-]{12,})')
UNSAFE=re.compile(r'^\.env($|\.)|\.jks$|\.keystore$|\.pfx$|\.key$|\.p12$|^local\.properties$|^auth\.json$|^id_rsa|\.logcat$',re.I)


def digest(path):
    with path.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()


def save(path,data):
    path.parent.mkdir(parents=True,exist_ok=True)
    d=json.dumps(data,indent=2,ensure_ascii=False,allow_nan=False)+'\n'
    if PRIVATE.search(d):raise ValueError('Potential credential in '+path.name)
    path.write_text(d,encoding='utf8')


def scrub(s):
    s=re.sub(r'\x1b\[[0-9;]*[mK]','',s)
    for raw,new in [(ROOT,'$PROJECT'),(ROOT.parent,'$WORK'),(Path.home(),'$HOME')]:
        if raw not in [Path('/'),Path('/home')]:s=s.replace(str(raw),new)
    s=re.sub(r'/tmp/(?:tmp|hs-|hoshino-|robolectric-)[^/\s",:]+','/tmp/anonymous',s)
    s=re.sub(r'(?i)(https?://[^/\s\'"]+/[^\s\'"?]*)\?[^\s\'"]+',r'\1?[redacted]',s)
    s=re.sub(r'(?i)((?:Authorization|Proxy-Authorization|Cookie|Set-Cookie):\s*).*',r'\1[redacted]',s)
    s=re.sub(r'(?i)((?:access_token|refresh_token|api_key|password|gateway_token)=)[^\s&]+',r'\1[redacted]',s)
    s=PRIVATE.sub('[redacted]',s)
    if PRIVATE.search(s):raise ValueError('Sensitive value could not be filtered')
    return s


def node_counts(text):
    stats={k:int(v) if v.isdigit() else float(v) for k,v in re.findall(
        r'^ℹ (tests|pass|fail|cancelled|skipped|todo|duration_ms) ([\d.]+)$',text,re.M)}
    assert len(stats)==7 and stats['tests']==sum(stats[k] for k in ('pass','fail','cancelled','skipped','todo'))
    stats['skippedCases']=[re.sub(r'\s*\([.\d]+ms\).*','',l[2:]) for l in text.splitlines() if '# SKIP' in l]
    stats['status']='FAIL' if stats['fail'] or stats['cancelled'] or stats['todo'] else (
        'PASS_WITH_SKIPS' if stats['skipped'] else 'PASS')
    return stats


def collect_logs(src,names,out=RECORD):
    out.mkdir(parents=True,exist_ok=True)
    results=[]
    for name in dict.fromkeys(names):
        if not re.fullmatch(r'[a-z0-9A-Z][\w.-]{0,84}',name):raise ValueError('Log label')
        f=src/(name+'.log')
        if f.is_symlink() or not f.is_file() or f.stat().st_size>5_000_000:raise ValueError('Bad report '+name)
        text=scrub(f.read_text(errors='replace'))
        target=out/f.name
        target.write_text(text,encoding='utf8')
        results.append(dict(file=f.name,bytes=target.stat().st_size,sha256=digest(target)))
    save(out/'build-records.json',results)
    return results


def summaries(xml_dir):
    suites=[]
    markers=[]
    for path in sorted(xml_dir.glob('TEST-*.xml')):
        root=ET.parse(path).getroot()
        attrs=root.attrib
        row=dict(suite=attrs['name'],tests=int(attrs['tests']),failed=int(attrs['failures']),
                 errors=int(attrs['errors']),skipped=int(attrs['skipped']),seconds=float(attrs['time']))
        tests=[]
        for case in root.findall('testcase'):
            status=next((tag.upper() for tag in ('failure','error','skipped') if case.find(tag) is not None),'PASS')
            tests.append([scrub(case.get('name')),status,float(case.get('time'))])
        assert row['tests']==len(tests)
        row['results']=tests
        suites.append(row)
        stdout=root.findtext('system-out') or ''
        for line in stdout.splitlines():
            if line.startswith(('M4_STEP_JVM ', 'M4 UI → ', 'actual ARM64 extraction SHA-256 ',
                                'AdaptiveChangeWait simulated', 'M4_TRIAL ', 'M4 Android entry ')):
                markers.append(scrub(line))
    if not suites:raise ValueError('No JUnit suite in '+str(xml_dir))
    stats={k:sum(s[k] for s in suites) for k in ['tests','failed','errors','skipped','seconds']}
    stats['passed']=stats['tests']-stats['failed']-stats['errors']-stats['skipped']
    stats['seconds']=round(stats['seconds'],3)
    stats['suites']=len(suites)
    stats['status']='FAIL' if stats['errors']+stats['failed'] else ('PASS_WITH_SKIPS' if stats['skipped'] else 'PASS')
    assert stats['passed']==sum(c[1]=='PASS' for r in suites for c in r['results'])
    return dict(summary=stats,annotations=markers,suites=suites)


def collect_junit(tag,modules):
    if not re.fullmatch('[a-zA-Z0-9-]+',tag):raise ValueError('Bad tag')
    for module in modules:
        src={'core':ROOT/'core-bridge/build/test-results/testDebugUnitTest',
             'app':ROOT/'app/build/test-results/testArm64DebugUnitTest'}[module]
        data=summaries(src)
        save(RECORD/(tag+'-'+module+'.json'),data)
        print(tag,module,data['summary'])
        for line in data['annotations']:print(line[:190])
        if data['summary']['status']=='FAIL':raise ValueError('JUnit failures')


def check_sources():
    import subprocess,sys
    sys.path.insert(0,str(ROOT/"tools"))
    from source_layout import EXTENSIONS
    def paths(cmd):
        return set(subprocess.check_output(['git',*cmd,'-z'],cwd=ROOT).decode().strip('\0').split('\0'))
    baseline='d4c73e4060e50cc6966d37309076415138db65c3'
    old=paths(['ls-tree','-r','--name-only',baseline])
    now=paths(['ls-files'])
    edited=paths(['diff','--name-only',baseline])
    violations=[]
    leaks=[]
    review=json.loads(Path(__file__).with_name('fixture-review.json').read_text())
    reviewed=[]
    total=0
    big=[]
    for name in sorted(now):
        f=ROOT/name
        if UNSAFE.search(f.name) or f.is_symlink() or not f.is_file() or any(
                p in ('.research','.gradle','.git','node_modules','.ssh','.android','.codex') for p in f.parts):
            leaks.append(name);continue
        if f.stat().st_size>1024*1024:big.append(name)
        raw=f.read_bytes()
        if b'\x00' in raw:continue
        text=raw.decode('utf8',errors='replace')
        if PRIVATE.search(text):
            matches=sorted(hashlib.sha256(line.strip().encode()).hexdigest()
                           for line in text.splitlines() if PRIVATE.search(line))
            if matches and review.get(name,{}).get('matchingLineHashes')==matches:
                reviewed.append(name)
            else:leaks.append(name)
        if f.suffix.lower() not in EXTENSIONS:continue
        total+=1
        lines=len(raw.splitlines())
        if lines>350:violations.append(dict(file=name,lines=lines,new=name not in old,edited=name in edited))
    return dict(baseline=baseline,tracked=len(now),sourceCount=total,over350=violations,
                newOver350=sum(v['new'] for v in violations),editedOver350=sum(v['edited'] for v in violations),
                packagingOversize=big,requiresReview=leaks,reviewedFixtures=len(reviewed))


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action',choices=['logs','junit','sources'])
    parser.add_argument('--from-logs',type=Path,default=DEFAULT)
    parser.add_argument('--extra',nargs='*',default=[])
    parser.add_argument('--tag',default='final-jvm')
    parser.add_argument('--modules',nargs='+',choices=['app','core'],default=['core','app'])
    args=parser.parse_args()
    if args.action=='logs':
        rows=collect_logs(args.from_logs,NAMES+args.extra)
        print('Sanitized logs:',len(rows))
    elif args.action=='junit':collect_junit(args.tag,args.modules)
    elif args.action=='sources':
        result=check_sources()
        save(RECORD/'source-scan.json',result)
        print({**result,'over350':len(result['over350'])})
        if result['requiresReview'] or result['packagingOversize']:raise SystemExit(1)
