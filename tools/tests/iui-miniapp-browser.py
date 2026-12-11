"""Optional offline desktop Chromium exercise of the exact bundled mini-app renderer.
No external network, Android impersonation, models or uploaded app files."""
import argparse, base64, json, pathlib, shutil, tempfile
from playwright.sync_api import sync_playwright
from html.parser import HTMLParser

root=pathlib.Path(__file__).resolve().parents[2]
raw=root/'app/src/main/res/raw'
acorn=(raw/'hoshino_iui_acorn.js').read_text()
runtime=(raw/'hoshino_iui_mini.js').read_text()
class Result(HTMLParser):
    collecting=False
    def handle_starttag(self,tag,attrs):
        if tag=='pre' and ('id','result') in attrs:self.collecting=True
    def handle_endtag(self,tag):
        if self.collecting and tag=='pre':self.collecting=False
    def handle_data(self,data):
        if self.collecting:self.value=data

def run(browser,document,check):
    with tempfile.TemporaryDirectory() as folder:
        folder=pathlib.Path(folder)
        cfg=base64.b64encode(json.dumps(dict(html=document,state={'count':2})).encode()).decode()
        out=folder/'check.html'
        scripts=['window.__events=[];window.hoshinoSurfaceHost={postMessage(m){window.__events.push(JSON.parse(m));}};',acorn,runtime]
        csp="default-src 'none'; script-src 'nonce-DemonstrationNonce123456'; connect-src 'none'; style-src 'unsafe-inline'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'"
        tags=''.join('<script nonce="DemonstrationNonce123456">'+s.replace('</script','<\\/script')+'</script>' for s in scripts)
        out.write_text('<!doctype html><meta charset=utf-8><meta http-equiv="Content-Security-Policy" content="'+csp+'"><body data-input="'+cfg+'"><main id="view"></main><pre id="result"></pre>'+tags)
        with sync_playwright() as pw:
            b=pw.chromium.launch(executable_path=str(pathlib.Path(browser).resolve()),headless=True,args=['--no-sandbox','--disable-dev-shm-usage','--disable-background-networking','--disable-component-update'])
            context=b.new_context(offline=True);page=context.new_page();page.goto(out.as_uri())
            early=page.evaluate("window.__events || []")
            assert not any(e['type']=='action' for e in early), "A script requested a native modal with no user gesture"
            button=page.locator('#view button')
            if button.count():
                # DOM-created event is not a trusted gesture; a real browser pointer event is.
                button.evaluate('(e)=>e.click()')
                assert not any(e['type']=='action' for e in page.evaluate('window.__events')), "Synthetic click emitted an owner action"
                button.click(timeout=4000)
            data=page.evaluate("""() => ({events:window.__events,text:document.getElementById("view").innerText,
                pixel:(()=>{const cv=document.querySelector('#view canvas');return cv?Array.from(cv.getContext('2d').getImageData(1,1,1,1).data):null;})()})""")
            b.close();check(data);return data

def normal(x):
    assert not any(e['type']=='fallback' for e in x['events']),x
    assert x['pixel']==[255,0,0,255],x
    assert '点击 4' in x['text'],x
    assert {'type':'action','key':'send','payload':{'count':4}} in x['events'],x
    assert {'type':'state','state':{'count':4}} in x['events'],x

def fallback(x):
    assert any(e['type']=='fallback' for e in x['events']),x
    assert not any(e['type']=='action' for e in x['events']),x

if __name__=='__main__':
    ap=argparse.ArgumentParser();ap.add_argument('--browser',default=shutil.which('chromium'));args=ap.parse_args()
    run(args.browser,'''<canvas id="cv" width="60" height="40"></canvas><button id="b">点击</button><script>
window.HoshinoUI.emit('send',{startup:true}); const canvas=document.getElementById('cv');const pen=canvas.getContext('2d');
pen.fillStyle='#ff0000';pen.fillRect(0,0,24,24);
let count=HoshinoUI.state.count;
document.getElementById('b').addEventListener('click', ()=>{count++;document.getElementById('b').textContent='点击 '+count;HoshinoUI.emit('local_compute',{count:count});window.HoshinoUI.emit('send',{count:count});});
</script>''',normal)
    run(args.browser,'<section>受限的组件</section><script>nonexistentSurfaceAPI();</script>',fallback)
    run(args.browser,'<section>限额</section><script>for(let i=0;i<90000;i++){let n=i*2;}</script>',fallback)
    print('3/3 offline Chromium mini-app checks passed (actual canvas pixel, restored state + click/action, unsupported API fallback, work budget fallback).')
