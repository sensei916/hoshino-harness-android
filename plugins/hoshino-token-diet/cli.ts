#!/usr/bin/node
import {compress,recall} from './rtk.js';
import {homedir} from 'node:os';
import {join} from 'node:path';
const dir=process.env.HOSHINO_LOG_DIR||join(homedir(),'.hoshino','logs');
const arg=(key:string)=>{const i=process.argv.indexOf(key);return i>=0?process.argv[i+1]:undefined;};
try{
  const uri=arg('--recall'),exit=Number(arg('--exit')??0);
  if(!Number.isInteger(exit)||exit<0||exit>255)throw Error('exit');
  if(uri)process.stdout.write((await recall(dir,uri,Number(arg('--offset')??0),Number(arg('--bytes')??8192))).text);
  else {console.log((await compress(dir,process.stdin,exit)).text);process.exitCode=exit;}
}catch{console.error('rtk-pipe 无法处理输入，请检查参数及本地日志目录');process.exitCode=2;}
