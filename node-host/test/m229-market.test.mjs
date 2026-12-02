// m2.29 插件市场：索引解析（兼容性、网页端插件、排序）、局域网地址拦截、Alpine 镜像参数、
// App 下载好的 tgz 安装（内核自带依赖软链、原子更新、包名/版本校验、步骤化报错）、AI 工具的源回退。
// 运行：node --test test/m229-market.test.mjs（需先 tsc 出 dist/）
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,mkdir,writeFile,readFile,readlink,lstat,rm} from 'node:fs/promises';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {execFileSync} from 'node:child_process';
import {Configuration} from '../dist/plugins/hoshino-m2/config.js';
import {compatOf,parse,isPrivateHost,checkUrl,apkArgs,isWebOnly,installArchive,marketInvoke,BUILTIN_SOURCES} from '../dist/plugins/hoshino-m2/market.js';

const INDEX = {
  format: 1, title: {en: 'Test', zh: '测试索引'},
  metadata: {categories: {tools: {title: {zh: '工具'}}, ui: {title: {zh: '界面'}}}, sortKeys: {'github-stars': {title: {zh: '星数'}, order: 'desc'}}},
  plugins: [
    {name: 'dsh-a', title: {zh: '甲'}, description: {zh: '★ 1,234 │ 第一个'}, metadata: {category: 'tools', sortKeys: {'github-stars': 5}}, versions: [{version: '1.0.0', publishTimestamp: 100, source: {type: 'npm'}, engines: {dsh: '>=0.2.0-0'}}]},
    {name: 'dsh-b', metadata: {category: 'tools', sortKeys: {'github-stars': 50}}, versions: [{version: '2.0.0', publishTimestamp: 300, source: {type: 'npm', registry: 'https://registry.npmjs.org/'}, engines: {dsh: '>=0.2.2-rc.1'}}]},
    {name: 'dsh-theme-x', metadata: {category: 'ui'}, versions: [{version: '0.1.0', publishTimestamp: 200, source: {type: 'npm'}}]},
    {name: 'dsh-git', versions: [{version: '0.3.0', source: {type: 'git', url: 'https://github.com/o/r', commit: 'a'.repeat(40), path: 'pkg'}}]},
    {name: 'bad-git', versions: [{version: '1.0.0', source: {type: 'git', url: 'http://x/y', commit: 'nope'}}]},
    {name: 'dsh-a', versions: [{version: '9.9.9', source: {type: 'npm'}}]},
    {name: 'dsh-c', versions: [{version: '3.0.0', publishTimestamp: 50, source: {type: 'npm'}, engines: {dsh: '>=0.2.3-alpha.2'}}]},
  ],
};

test('parse: compatibility, recommended, web-only, cleaned description, invalid sources dropped', async () => {
  const idx = await parse('https://example.com/index.json', INDEX);
  assert.equal(idx.title, '测试索引');
  assert.deepEqual(idx.plugins.map(p => p.name), ['dsh-a', 'dsh-b', 'dsh-theme-x', 'dsh-git', 'dsh-c']);
  assert.equal(idx.plugins[4].recommended, undefined, '>=0.2.3-alpha.2 is a later patch line → incompatible');
  const a = idx.plugins[0];
  assert.equal(a.description, '第一个');
  assert.equal(a.recommended.version, '1.0.0');
  const b = idx.plugins[1];
  assert.equal(b.recommended.version, '2.0.0', '>=0.2.2-rc.1 is on the same 0.2.2 prerelease line as 0.2.2-alpha.2 → loose');
  assert.equal(b.recommended.loose, true);
  assert.equal(a.recommended.loose, false);
  assert.equal(b.latest.version, '2.0.0');
  assert.equal(idx.plugins[2].web, true);
  assert.equal(isWebOnly('dsh-client-ui-foo', ''), true);
  assert.equal(isWebOnly('dsh-kanban', 'workflow'), false);
});

test('compatOf: strict / loose on the same patch prerelease line / real gaps stay incompatible', async () => {
  const semver = (await import('semver')).default;
  const c = r => compatOf(r, '0.2.2-alpha.2', semver);
  for (const r of [undefined, '', '>=0.2.0', '>=0.2.0-rc.2', '>=0.2.1-rc.2 <0.3.0', '>=0.2.0-0 <0.4.0-0', '0.2.2-alpha.2', '>=0.2.1-0 <0.3.0 || >=0.2.3-0 <0.3.0-0'])
    assert.equal(c(r), 'strict', String(r));
  for (const r of ['>=0.2.2-rc.1', '>=0.2.2-rc.1 <0.3.0-0', '>=0.2.2-rc.5 <0.3.0', '^0.2.2-rc.1', '0.2.2-rc.5', '>=0.2.2-rc.1 <0.2.3-0', '~0.2.2-rc.3'])
    assert.equal(c(r), 'loose', r);
  for (const r of ['>=0.2.3-alpha.2', '^0.2.3-alpha.3', '>=0.2.3-0 <0.3.0-0', '0.2.0-rc.2', '0.2.1-rc.5', '^0.1.0-rc.6', '>=0.3.0', '<0.2.2-alpha.1'])
    assert.equal(c(r), false, r);
  assert.equal(c('not a range %%'), null);
  assert.equal(compatOf('>=1.0.0', '1.0.0', null), null, 'no semver module → unknown');
  // A released DSH gets no loosening.
  assert.equal(compatOf('>=0.2.3-rc.1', '0.2.2', semver), false);
});

test('private / LAN / mDNS hosts are refused', () => {
  for (const h of ['localhost', '127.0.0.1', '10.1.2.3', '192.168.1.5', '172.20.0.1', '169.254.1.1', 'printer.local', 'nas.lan', '::1', 'fd00::1', 'fe80::1', 'intranet'])
    assert.equal(isPrivateHost(h), true, h);
  for (const h of ['registry.npmmirror.com', 'cdn.jsdelivr.net', '8.8.8.8', '172.32.0.1'])
    assert.equal(isPrivateHost(h), false, h);
  assert.throws(() => checkUrl('http://example.com/i.json'), /https/);
  assert.throws(() => checkUrl('https://192.168.1.2/i.json'), /局域网/);
  assert.equal(checkUrl('https://dshopen.org/index.json'), 'https://dshopen.org/index.json');
});

test('apk mirror arguments only for a well-formed https mirror', () => {
  assert.deepEqual(apkArgs('https://mirrors.aliyun.com/alpine', 'v3.23'), ['--repositories-file', '/dev/null', '-X', 'https://mirrors.aliyun.com/alpine/v3.23/main', '-X', 'https://mirrors.aliyun.com/alpine/v3.23/community']);
  assert.deepEqual(apkArgs('http://mirrors.aliyun.com/alpine', 'v3.23'), []);
  assert.deepEqual(apkArgs('https://x.com/a;rm -rf', 'v3.23'), []);
  assert.deepEqual(apkArgs(null, 'v3.23'), []);
});

async function pack(root, file, pkg, extra = {}) {
  const work = await mkdtemp(join(tmpdir(), 'pkg-'));
  await mkdir(join(work, 'package'), {recursive: true});
  await writeFile(join(work, 'package', 'package.json'), JSON.stringify(pkg));
  for (const [name, body] of Object.entries({'index.js': 'export const name = "demo"; export function apply() {}\n', ...extra})) await writeFile(join(work, 'package', name), body);
  await mkdir(join(root, 'market-downloads'), {recursive: true});
  execFileSync('tar', ['-czf', join(root, 'market-downloads', file), '-C', work, 'package']);
  await rm(work, {recursive: true, force: true});
}

test('installArchive: kernel-provided deps are linked, entry written, update is atomic, record kept', async () => {
  const root = await mkdtemp(join(tmpdir(), 'mkt-'));
  const config = new Configuration(root); await config.reload();
  const pkg = {name: '@demo/dsh-x', version: '1.0.0', type: 'module', main: 'index.js', dependencies: {'@deepseek-ai/schemastery': '^3.18.0'}, peerDependencies: {'@deepseek-ai/cordis': '^4.0.0'}};
  await pack(root, 'demo-1.0.0.tgz', pkg);
  const r = await installArchive(config, {file: 'market-downloads/demo-1.0.0.tgz', name: '@demo/dsh-x', version: '1.0.0', kind: 'npm', source: 'https://example.com/index.json', integrity: 'sha512-abc', host: 'cdn.npmmirror.com'});
  assert.equal(r.ok, true, JSON.stringify(r));
  assert.equal(r.id, 'demo-dsh-x');
  assert.deepEqual(r.dependencies.linkedFromKernel.sort(), ['@deepseek-ai/cordis', '@deepseek-ai/schemastery']);
  assert.deepEqual(r.dependencies.installed, []);
  const entry = await readFile(join(root, 'plugins', 'demo-dsh-x', 'index.js'), 'utf8');
  assert.match(entry, /market-packages\/demo-dsh-x\/node_modules\/@demo\/dsh-x\/index\.js/);
  const link = await readlink(join(root, 'market-packages', 'demo-dsh-x', 'node_modules', '@deepseek-ai', 'cordis'));
  assert.match(link, /node_modules\/@deepseek-ai\/cordis$/);
  const mod = await import(join(root, 'plugins', 'demo-dsh-x', 'index.js'));
  assert.equal(mod.name, 'demo');
  assert.equal(config.get('market.json').installs['@demo/dsh-x'].version, '1.0.0');
  await assert.rejects(lstat(join(root, 'market-downloads', 'demo-1.0.0.tgz')), 'downloaded archive is cleaned up');
  // 更新：用户改过的 config.json 不被覆盖
  await writeFile(join(root, 'plugins', 'demo-dsh-x', 'config.json'), '{"keep":true}');
  await pack(root, 'demo-1.1.0.tgz', {...pkg, version: '1.1.0'});
  const u = await installArchive(config, {file: 'market-downloads/demo-1.1.0.tgz', name: '@demo/dsh-x', version: '1.1.0', kind: 'npm'});
  assert.equal(u.ok, true);
  assert.equal(JSON.parse(await readFile(join(root, 'market-packages', 'demo-dsh-x', 'node_modules', '@demo', 'dsh-x', 'package.json'), 'utf8')).version, '1.1.0');
  assert.equal(await readFile(join(root, 'plugins', 'demo-dsh-x', 'config.json'), 'utf8'), '{"keep":true}');
  // forget
  await marketInvoke({}, config, 'forget', {name: '@demo/dsh-x'});
  assert.equal(config.get('market.json').installs['@demo/dsh-x'], undefined);
  await rm(root, {recursive: true, force: true});
});

test('installArchive: name / version mismatch and bad paths fail with a step', async () => {
  const root = await mkdtemp(join(tmpdir(), 'mkt-'));
  const config = new Configuration(root); await config.reload();
  await pack(root, 'evil-1.0.0.tgz', {name: 'evil', version: '1.0.0'});
  const r = await installArchive(config, {file: 'market-downloads/evil-1.0.0.tgz', name: 'dsh-good', version: '1.0.0', kind: 'npm'});
  assert.equal(r.ok, false); assert.equal(r.step, '校验'); assert.match(r.error, /包名不符/);
  await pack(root, 'v-1.0.0.tgz', {name: 'dsh-v', version: '1.0.0'});
  const v = await installArchive(config, {file: 'market-downloads/v-1.0.0.tgz', name: 'dsh-v', version: '2.0.0', kind: 'npm'});
  assert.equal(v.ok, false); assert.match(v.error, /版本不符/);
  await assert.rejects(installArchive(config, {file: '../etc/passwd', name: 'x', kind: 'npm'}), /路径无效/);
  await writeFile(join(root, 'market-downloads', 'broken.tgz'), 'not a tarball');
  const b = await installArchive(config, {file: 'market-downloads/broken.tgz', name: 'dsh-b', kind: 'npm'});
  assert.equal(b.ok, false); assert.equal(b.step, '解压');
  await rm(root, {recursive: true, force: true});
});

test('sources: builtins can be hidden and restored, custom sources kept; agent install goes through the app downloader', async () => {
  const root = await mkdtemp(join(tmpdir(), 'mkt-'));
  const config = new Configuration(root); await config.reload();
  await mkdir(join(root, 'market-cache'), {recursive: true});
  const file = 'market-cache/' + 'a'.repeat(64) + '.json';
  await writeFile(join(root, file), JSON.stringify(INDEX));
  const fetched = [];
  const hooks = {
    fetchIndex: async url => { fetched.push(url); return file; },
    fetchPackage: async spec => { await pack(root, 'dsh-a-1.0.0.tgz', {name: 'dsh-a', version: '1.0.0', type: 'module', main: 'index.js'}); return {file: 'market-downloads/dsh-a-1.0.0.tgz', host: 'test', spec}; },
    reload: async () => {},
  };
  let s = (await marketInvoke({}, config, 'sources', {}, hooks)).sources;
  assert.deepEqual(s.map(x => x.url), BUILTIN_SOURCES.map(x => x.url));
  s = (await marketInvoke({}, config, 'source-remove', {url: BUILTIN_SOURCES[2].url}, hooks)).sources;
  assert.equal(s.length, 2);
  s = (await marketInvoke({}, config, 'source-add', {url: 'https://example.org/idx.json'}, hooks)).sources;
  assert.equal(s.at(-1).url, 'https://example.org/idx.json'); assert.equal(s.at(-1).builtin, false);
  const q = await marketInvoke({}, config, 'query', {url: 'https://example.org/idx.json', hideWeb: true, sort: 'popular'}, hooks);
  assert.equal(q.hiddenWeb, 1);
  assert.deepEqual(q.plugins.map(p => p.name), ['dsh-b', 'dsh-a', 'dsh-git', 'dsh-c']);
  assert.equal(q.plugins[0].compatible, true); assert.equal(q.plugins[0].looseCompat, true); assert.equal(q.plugins[0].requires, null);
  assert.equal(q.plugins[3].compatible, false); assert.equal(q.plugins[3].requires, '>=0.2.3-alpha.2');
  const resolved = await marketInvoke({}, config, 'resolve', {url: 'https://example.org/idx.json', name: 'dsh-git'}, hooks);
  assert.deepEqual(resolved.git, {url: 'https://github.com/o/r', commit: 'a'.repeat(40), path: 'pkg'});
  assert.equal((await marketInvoke({}, config, 'resolve', {url: 'https://example.org/idx.json', name: 'dsh-b'}, hooks)).version, '2.0.0', 'loose-compatible resolves without force');
  await assert.rejects(marketInvoke({}, config, 'resolve', {url: 'https://example.org/idx.json', name: 'dsh-c'}, hooks), /兼容/);
  const forced = await marketInvoke({}, config, 'resolve', {url: 'https://example.org/idx.json', name: 'dsh-c', force: true}, hooks);
  assert.equal(forced.version, '3.0.0');
  const r = await marketInvoke({}, config, 'agent-install', {name: 'dsh-a', source: 'https://example.org/idx.json'}, hooks);
  assert.equal(r.ok, true, JSON.stringify(r));
  const inst = await marketInvoke({}, config, 'installed', {}, hooks);
  assert.equal(inst.plugins[0].name, 'dsh-a'); assert.equal(inst.plugins[0].update, false);
  const un = await marketInvoke({}, config, 'agent-uninstall', {name: 'dsh-a'}, hooks);
  assert.equal(un.ok, true);
  await assert.rejects(lstat(join(root, 'plugins', 'dsh-a')));
  await marketInvoke({}, config, 'source-reset', {}, hooks);
  assert.equal((await marketInvoke({}, config, 'sources', {}, hooks)).sources.length, 3);
  assert.ok(fetched.includes('https://example.org/idx.json'));
  await rm(root, {recursive: true, force: true});
});
