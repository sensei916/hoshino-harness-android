"""Read only APK bytes, compiled manifest and test reports. No executable is extracted."""
from pathlib import Path, PurePosixPath
from hashlib import sha256
from xml.etree.ElementTree import parse
from zipfile import ZipFile
import json
import re
import sys


def digest(stream):
    h = sha256()
    for b in iter(lambda: stream.read(1024 * 1024), b''):
        h.update(b)
    return h.hexdigest()


def files(root):
    if root.is_symlink() or not root.is_dir():
        raise ValueError('missing staged assets')
    output = {}
    for p in sorted(root.rglob('*')):
        if p.is_symlink() or not p.resolve().is_relative_to(root.resolve()):
            raise ValueError('linked asset')
        if p.is_file():
            name = p.relative_to(root).as_posix()
            with p.open('rb') as src:
                output[name] = digest(src)
    return output


def compare(apk, assets, prefix=''):
    expected = files(assets)
    packed = {}
    with ZipFile(apk) as zf:
        if len(zf.namelist()) != len(set(zf.namelist())):
            raise ValueError('duplicate entry')
        if zf.testzip():
            raise ValueError('CRC mismatch')
        base = 'assets/' + prefix
        for info in zf.infolist():
            name = info.filename
            if PurePosixPath(name).is_absolute() or '..' in PurePosixPath(name).parts or '\\' in name:
                raise ValueError('noncanonical name')
            if info.is_dir() or not name.startswith(base):
                continue
            with zf.open(info) as src:
                packed[name[len(base):]] = digest(src)
    missing = sorted(set(expected) - set(packed))
    extra = sorted(set(packed) - set(expected))
    changed = sorted(k for k in expected.keys() & packed.keys() if expected[k] != packed[k])
    return dict(pass_=bool(expected) and not (missing or extra or changed), expected=len(expected), actual=len(packed),
                missing=len(missing), extra=len(extra), changed=len(changed), sha256=packed)


def unit_tests(folder):
    counts = {k: 0 for k in ('tests', 'failures', 'errors', 'skipped')}
    for p in folder.rglob('TEST-*.xml'):
        if p.is_symlink() or not p.resolve().is_relative_to(folder.resolve()):
            raise ValueError('linked test result')
        tree = parse(p).getroot()
        for k in counts:
            counts[k] += int(tree.get(k, '0'))
    counts['pass_'] = counts['tests'] > counts['skipped'] and counts['failures'] == counts['errors'] == 0
    return counts


def manifest(path, text):
    ns = '{http://schemas.android.com/apk/res/android}name'
    root = parse(path).getroot()
    declared = {e.attrib.get(ns) for e in root if e.tag.startswith('uses-permission')}
    installed = set(re.findall(r"uses-permission[^:]*: name='([^']+)'", text))
    protected = ('CAMERA', 'READ_CONTACTS', 'READ_CALL_LOG', 'READ_SMS', 'SEND_SMS', 'RECORD_AUDIO',
                 'ACCESS_FINE_LOCATION', 'SYSTEM_ALERT_WINDOW', 'MANAGE_EXTERNAL_STORAGE', 'REQUEST_INSTALL_PACKAGES')
    unexpected = sorted(p for p in installed-declared if p.split('.')[-1] in protected)
    return dict(pass_='package:' in text and not unexpected, count=len(installed), unexpected=unexpected)


if __name__ == '__main__':
    config = json.load(sys.stdin)
    result = compare(Path(config['apk']), Path(config['assets']), config.get('prefix', ''))
    result.pop('sha256')
    print(json.dumps(dict(assets=result, tests=unit_tests(Path(config['reports'])),
                          manifest=manifest(Path(config['manifest']), config['permissions']))))
