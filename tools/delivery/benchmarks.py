#!/usr/bin/env python3
"""Keep every sample summary, exit status and workload for the four public benchmark drivers."""
import os,json,re,time,subprocess,argparse
from evidence import ROOT,CHECKS,save,scrub


def run(label):
    dest=CHECKS/'benchmarks'/label
    dest.mkdir(parents=True,exist_ok=False)
    data=[]
    for case in ('uds-rtt','codegraph','cdp-step','m4-token-suite'):
        path='node-host/bench/'+case+'.mjs'
        row=dict(benchmark=case,command='node '+path,startLoad=os.getloadavg(),started=time.time())
        try:
            result=subprocess.run(['node',path],cwd=ROOT,env=dict(os.environ,OPENBLAS_NUM_THREADS='1',OMP_NUM_THREADS='1'),
                                  stderr=subprocess.STDOUT,stdout=subprocess.PIPE,text=True,timeout=300)
            row.update(exit=result.returncode,endLoad=os.getloadavg(),finished=time.time())
            log=result.stdout
            (dest/(case+'.log')).write_text(scrub(log))
            report=next(json.loads(line) for line in reversed(log.splitlines()) if line.startswith('{"benchmark":'))
            if report['benchmark']!=case:raise ValueError('Unexpected case')
            row.update(result=report,status='PASS' if report['pass'] and result.returncode==0 else 'FAIL')
        except (ValueError,StopIteration,subprocess.TimeoutExpired,KeyError) as err:
            row.update(status='ERROR',error=type(err).__name__)
        data.append(row)
        print(case,row['status'],{k:v for k,v in row.get('result',{}).items() if k in ['p50','p95','p99','saved']},flush=True)
        save(dest/'trials.json',data)
    return int(any(d['status']!='PASS' for d in data))


if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('label')
    label=p.parse_args().label
    if not re.fullmatch(r'[A-Za-z][A-Za-z0-9_-]{0,30}',label):raise ValueError('Invalid label')
    raise SystemExit(run(label))
