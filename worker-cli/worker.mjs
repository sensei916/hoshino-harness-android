#!/usr/bin/env node
import {readFile} from 'node:fs/promises';
import {join} from 'node:path';
import {homedir} from 'node:os';
import {createInterface} from 'node:readline/promises';
import {startWorker} from './lib/hoshino-mesh/worker.js';

const env=process.env;
if(process.argv[2]!=='up'){
  console.log('用法  hoshino-worker up\n首次配对使用手机算力页的设备公钥。默认仅监听回环地址。');
  process.exitCode=process.argv.includes('--help')?0:2;
}else{
  const rl=createInterface({input:process.stdin,output:process.stdout});
  const ask=async(s,def)=>process.stdin.isTTY?(await rl.question(s)).trim()||def:def;
  const host=env.HOSHINO_BIND??await ask('本机局域网或 Tailscale IPv4，回车使用 SSH 隧道 127.0.0.1  ','127.0.0.1');
  const pub=env.HOSHINO_PHONE_PUBLIC??await ask('在手机「算力节点」页复制设备公钥  ','');
  rl.close();
  try{
    const writer=env.HOSHINO_WRITER_POLICY?JSON.parse(await readFile(env.HOSHINO_WRITER_POLICY,'utf8')):undefined;
    const server=await startWorker(join(homedir(),'.hoshino-worker'),host,Number(env.HOSHINO_PORT??17732),pub.split(',').map(k=>k.trim()),{
      chrome:env.HOSHINO_CHROME,origin:env.HOSHINO_LOCAL_ORIGIN,gradleProject:env.HOSHINO_GRADLE_PROJECT,
      cargoProject:env.HOSHINO_CARGO_PROJECT,encoder:env.HOSHINO_ENCODER,
      cmakeProject:env.HOSHINO_CMAKE_BUILD,indexProject:env.HOSHINO_INDEX_PROJECT,
      ffmpeg:env.HOSHINO_FFMPEG,blender:env.HOSHINO_BLENDER,
    },{writer,mdns:env.HOSHINO_MDNS==='1'});
    console.log('自有设备协作 v2 · 发现广播'+(server.advertising?'已启用':'未启用')+' · 写入引擎 '+(server.catalog.drivers.join(' / ')||'未启用'));
    console.log('已启用 '+server.catalog.tasks.join(' · '));
    console.log('请将以下公开配对卡粘贴到手机并核对指纹');
    console.log(JSON.stringify(server.peer));
    const stop=()=>void server.close();
    process.once('SIGINT',stop);process.once('SIGTERM',stop);
  }catch(e){
    console.error(e.message==='PAIR_FIRST'?'需要本机私网地址和一部手机的 64 位十六进制公钥。':'启动失败，请检查端口、OpenSSL 与私有目录权限。');
    process.exitCode=1;
  }
}
