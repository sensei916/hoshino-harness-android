export const project=`<!doctype html><html lang="zh-Hans"><meta charset=utf-8><meta name="viewport" content="width=device-width,initial-scale=1">
<style>*{box-sizing:border-box}body{margin:0;background:#0b141d;color:#e6faf9;font:18px sans-serif;display:grid;place-items:center;min-height:100vh}
main{width:min(87vw,670px);padding:clamp(18px,4vw,45px);border:1px solid #274455;background:#102330;border-radius:29px}
h1{font-size:clamp(23px,5vw,46px);margin:.7em 0}small{letter-spacing:3px;color:#8cbac2;font-weight:bold}
strong{color:#86e4cc}button{margin:24px 0 0;border:0;border-radius:99px;background:#89f4db;font:600 18px sans-serif;color:#102331;padding:14px 25px}
output{margin-left:20px}section{height:23px;border-radius:15px;padding:4px;background:#263c49}i{display:block;height:15px;width:33%;background:#87eedb;border-radius:15px;animation:m 2.6s linear infinite alternate}@keyframes m{to{transform:translateX(200%)}}</style>
<main><small>HOSHINO / WEB LAB</small><h1>触控预览 <strong>·</strong> <span id="size"></span></h1>
<section aria-label="运行轨迹"><i></i></section><button type=button id=button>执行一步</button><output id=result>就绪</output></main>
<script>let n=0;size.textContent=innerWidth+' × '+innerHeight;button.addEventListener('click',()=>result.textContent='完成 '+(++n))</script></html>`;
export const tap={kind:'tap',selector:'#button'};
