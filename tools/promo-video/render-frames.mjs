#!/usr/bin/env node
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
const render=fileURLToPath(new URL('render.py',import.meta.url));
const result=spawnSync('python3',[render,...process.argv.slice(2)],{
  stdio:'inherit',env:{...process.env,OPENBLAS_NUM_THREADS:'1',PYTHONUNBUFFERED:'1'}});
if(result.error)throw result.error;
process.exitCode=result.status??1;
