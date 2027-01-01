#!/usr/bin/python3
"""Pull only successful develop releases. Installed by an administrator."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
from urllib.request import urlopen

STATE = Path('/var/lib/pws-deploy')
REPO = 'pjh213/PrivateWorkSpace_Backend'
API = 'https://api.github.com/repos/' + REPO
ASSET = 'app.jar'
LIMIT = 100 * 1024 * 1024


def get(path):
    with urlopen(API + path, timeout=20) as response:
        return json.load(response)


def head():
    sha = get('/branches/develop')['commit']['sha']
    if not re.fullmatch('[0-9a-f]{40}', sha):
        raise ValueError('invalid commit')
    return sha


def artifact(sha):
    runs = get('/actions/runs?branch=develop&event=push&head_sha=' + sha)
    for run in runs['workflow_runs']:
        if (run['path'] != '.github/workflows/ci.yml' or
                run['head_sha'] != sha or run['head_branch'] != 'develop' or
                run['event'] != 'push' or run['head_repository']['full_name'] != REPO):
            continue
        if run['conclusion'] != 'success':
            return None
        tag = f"deploy-{sha}-{int(run['id'])}-{int(run['run_attempt'])}"
        release = get('/releases/tags/' + tag)
        if release['tag_name'] != tag or release['draft']:
            raise ValueError('invalid release')
        item, = [a for a in release['assets'] if a['name'] == ASSET]
        url = f'https://github.com/{REPO}/releases/download/{tag}/{ASSET}'
        if item['browser_download_url'] != url or not 0 < item['size'] <= LIMIT:
            raise ValueError('invalid asset')
        return item
    return None


def download(item, dest):
    digest = hashlib.sha256()
    with urlopen(item['browser_download_url'], timeout=45) as src, dest.open('xb') as out:
        if not src.url.startswith('https://'):
            raise ValueError('insecure transport')
        while chunk := src.read(65536):
            if out.tell() + len(chunk) > item['size']:
                raise ValueError('oversized asset')
            out.write(chunk)
            digest.update(chunk)
    if dest.stat().st_size != item['size'] or 'sha256:' + digest.hexdigest() != item['digest']:
        raise ValueError('digest mismatch')


import zipfile

LIVE = Path('/opt/PrivateWorkSpace/build/libs/PrivateWorkSpace-0.0.1-SNAPSHOT.jar')
PREVIOUS = LIVE.with_name('previous.jar')
NEXT = LIVE.with_name('next.jar')


def prepare(archive):
    with zipfile.ZipFile(archive) as jar:
        if 'META-INF/MANIFEST.MF' not in jar.namelist():
            raise ValueError('missing manifest')
    shutil.copyfile(archive, NEXT)
    NEXT.chmod(0o644)
    shutil.copyfile(LIVE, PREVIOUS)


def restart():
    subprocess.run(['systemctl', 'restart', 'privateworkspace-public',
                    'privateworkspace-backend'], check=True, timeout=120)


def activate():
    NEXT.replace(LIVE)
    restart()


def restore():
    shutil.copyfile(PREVIOUS, NEXT)
    NEXT.chmod(0o644)
    activate()
    check()


def check():
    for _ in range(60):
        if all(subprocess.run(
                ['curl', '-s', '-m', '2', '-o', '/dev/null', '-w', '%{http_code}',
                 f'http://127.0.0.1:{port}/api/auth/me'],
                capture_output=True).stdout == b'401' for port in (18086, 18080)):
            return
        time.sleep(2)
    raise RuntimeError('authentication endpoint unhealthy')


def save(key, value):
    tmp = STATE / 'writing'
    tmp.write_text(value + '\n')
    tmp.replace(STATE / key)


def main():
    pending = STATE / 'pending'
    current = STATE / 'current'
    failed = STATE / 'failed'
    if pending.exists():
        sha = pending.read_text().strip()
        if current.read_text().strip() != sha:
            save('failed', sha)
            restore()
        pending.unlink()
        return
    if sys.argv[1:] == ['--check']:
        check()
        print('healthy', head())
        return
    sha = head()
    if sha == current.read_text().strip():
        return
    if failed.exists() and sha == failed.read_text().strip():
        sys.exit('blocked after rollback: ' + sha)
    item = artifact(sha)
    if item is None:
        print('waiting for CI', sha)
        return
    with tempfile.TemporaryDirectory(dir=STATE) as directory:
        archive = Path(directory) / ASSET
        download(item, archive)
        prepare(archive)
        if head() != sha:
            return
        save('pending', sha)
        try:
            activate()
            check()
            save('current', sha)
        except Exception:
            save('failed', sha)
            restore()
            pending.unlink()
            raise
        pending.unlink()
        print('deployed', sha)


if __name__ == '__main__':
    main()
