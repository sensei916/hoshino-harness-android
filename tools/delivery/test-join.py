"""Check the offline Drive volume picker with actual downloads, missing parts and same-size damage."""
import argparse, json, os, tempfile
from pathlib import Path
from playwright.sync_api import sync_playwright
from volumes import digest

parser=argparse.ArgumentParser()
parser.add_argument('folder',type=Path)
parser.add_argument('--corrupt',action='store_true')
args=parser.parse_args()
base=args.folder.resolve()
manifest=json.loads((base/'parts.json').read_bytes())
items=[base/p['file'] for p in manifest['parts']]
observed={'file':manifest['file'],'parts':len(items)}
with sync_playwright() as pw,tempfile.TemporaryDirectory() as temp:
    browser=pw.chromium.launch(executable_path=os.environ['HOSHINO_CHROME'],headless=True,chromium_sandbox=True)
    context=browser.new_context(accept_downloads=True,viewport={'width':390,'height':844},has_touch=True,offline=True)
    page=context.new_page()
    page.set_default_timeout(120000)
    errors=[]
    page.on('pageerror',lambda e:errors.append(str(e)[:160]))
    page.on('request',lambda req:errors.append('unexpected network request') if req.url.startswith(('http:', 'https:')) else None)
    page.goto((base/'join.html').as_uri())
    def select(paths):
        with page.expect_file_chooser() as picker:
            page.locator('#choose').tap()
        picker.value.set_files(paths)
        page.locator('#choose:enabled').wait_for()
        assert not errors,errors
    select(items[1:][::-1])
    assert not page.locator('#save').is_visible()
    assert '还差 1 卷' in page.locator('#status').inner_text(),page.locator('#status').inner_text()
    observed['missingPrevented']=True
    assert page.evaluate('document.documentElement.scrollWidth<=390')
    if args.corrupt:
        bad=Path(temp)/items[0].name
        with bad.open('wb') as f:f.truncate(items[0].stat().st_size)
        select([bad])
        assert '内容不符' in page.locator('#status').inner_text(),page.locator('#status').inner_text()
        assert not page.locator('#save').is_visible()
        observed['corruptionPrevented']=True
    select([items[0]])
    assert page.locator('#save').is_visible(),page.locator('#status').inner_text()
    page.screenshot(path=base/'ready.png',full_page=True)
    with page.expect_download() as finished:
        page.locator('#save').tap()
    file=finished.value
    assert file.suggested_filename==manifest['file'],file.suggested_filename
    local=file.path()
    assert local.stat().st_size==manifest['bytes']
    assert digest(local)==manifest['sha256']
    observed.update(offline=True,browser=browser.version,sha256=manifest['sha256'],downloadBytes=local.stat().st_size,matched=True)
    assert not errors,errors
    context.close()
    browser.close()
(base/'join-test.json').write_text(json.dumps(observed,indent=2)+'\n')
print(json.dumps(observed))
