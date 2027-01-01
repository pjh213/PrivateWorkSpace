#!/usr/bin/python3
"""Collect fixed checks on Proxmox. No guest output is forwarded to the UI."""
import datetime as dt
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time

LOG = Path('/var/log/pws-health')
PUBLISH = ('set -eu; umask 077; cd /var/lib/pws-health; '
           'cat > report.tmp; chmod 644 report.tmp; mv -f report.tmp report.json')
SSH = ['ssh', '-oBatchMode=yes', '-oConnectTimeout=5', '-oStrictHostKeyChecking=yes']


def run(*args, data=None):
    try:
        result = subprocess.run(args, input=data, capture_output=True, timeout=14)
        return result.stdout.strip() if result.returncode == 0 else None
    except (OSError, subprocess.TimeoutExpired):
        return None


def service(host, command):
    return run(*SSH, host, command) is not None


def usage(path):
    space = shutil.disk_usage(path)
    return round(100 * (1 - space.free / space.total))


def errors(host, units):
    # Read only the matching count over SSH. Never transport raw journal entries.
    command = ("set -o pipefail; journalctl --no-pager --since '5 minutes ago' -o cat "
               + units + " | awk '/ ERROR |Failed to start|Failed with result|\\[crit\\]/{n++} END{print n+0}'")
    if host == 'nextcloud':
        count = run('pct', 'exec', '102', '--', 'bash', '-c', command)
    else:
        count = run(*SSH, host, command)
    return int(count) if count and count.isdigit() else -1


def collect():
    host = os.environ['PWS_HOST']
    files = os.environ['NC_HOST']
    usb = Path('/mnt/pws-files')
    mounted = run('findmnt', '-n', '-o', 'UUID', '--mountpoint', usb) == os.environ['USB_UUID'].encode()
    checks = {}
    for number in (100, 101, 102):
        checks['ct' + str(number)] = run('pct', 'status', str(number)) == b'status: running'
    checks['backend'] = service('rocky9', 'systemctl is-active --quiet privateworkspace-public')
    checks['database'] = service('rocky9', 'runuser -u postgres -- psql -XAtq -d privateworkspace -c "SELECT 1" | grep -qx 1')
    checks['deploy'] = all(service(h, 'systemctl is-active --quiet pws-deploy.timer && '
                                 'test "$(systemctl show -p Result --value pws-deploy)" = success')
                           for h in ('rocky9', 'npm'))
    checks['proxy'] = service('npm', 'systemctl is-active --quiet pws-https')
    checks['dns'] = service('npm', 'systemctl is-active --quiet pws-duck.timer && '
                            'test "$(systemctl show -p Result --value pws-duck)" = success')
    checks['tls'] = service('npm', 'systemctl is-active --quiet pws-renew.timer && '
                            'for cert in /etc/letsencrypt/live/*/cert.pem; do '
                            'openssl x509 -checkend 1209600 -noout -in "$cert" || exit 1; done')
    curl = ['curl', '-fsS', '--max-time', '9', '--max-filesize', '65536']
    checks['website'] = b'id="root"' in (run(*curl, 'https://' + host + '/') or b'')
    checks['api'] = run('curl', '-sS', '--max-time', '9', '-o', '/dev/null', '-w', '%{http_code}',
                        'https://' + host + '/api/auth/me') == b'401'
    try:
        status = json.loads(run(*curl, 'https://' + files + '/status.php') or b'{}')
        checks['cloud'] = (status.get('installed') is True and status.get('maintenance') is False
                           and status.get('needsDbUpgrade') is False)
    except (ValueError, AttributeError):
        checks['cloud'] = False
    checks['cloudDb'] = run('pct', 'exec', '102', '--', 'runuser', '-u', 'postgres', '--',
                            'psql', '-XAtq', '-d', 'ncfiles', '-c', 'SELECT 1') == b'1'
    checks['redis'] = run('pct', 'exec', '102', '--', 'redis-cli', '-s',
                          '/run/redis/redis-server.sock', 'ping') == b'PONG'
    last = run('pct', 'exec', '102', '--', '/usr/local/sbin/occ', 'config:app:get', 'core', 'lastcron')
    checks['cron'] = bool(last and last.isdigit() and 0 <= time.time() - int(last) < 1200)
    checks['storage'] = mounted and (usb / 'data/.ncdata').is_file() and run(
        'pct', 'exec', '102', '--', 'mountpoint', '-q', '/srv/ncdata') is not None
    root = usage('/')
    external = usage(usb) if mounted else -1
    checks['rootSpace'] = root < 85
    checks['usbSpace'] = 0 <= external < 85
    counts = dict(app=errors('rocky9', '-u privateworkspace-public -u pws-deploy'),
                  edge=errors('npm', '-u pws-https -u pws-deploy -u pws-duck -u pws-renew'),
                  files=errors('nextcloud', '-u apache2 -u redis-server -u postgresql@17-main'))
    return dict(at=int(time.time()), checks=checks, root=root, usb=external, errors=counts)


def history(rows, now):
    changes = []
    previous = None
    for row in rows:
        if previous and row['at'] - previous['at'] > 720:
            changes.append(dict(at=row['at'], code='gap', ok=False))
        for key, ok in row['checks'].items():
            if ok != (previous or {}).get('checks', {}).get(key, True):
                changes.append(dict(at=row['at'], code=key, ok=ok))
        previous = row
    return dict(samples=[row for row in rows if row['at'] >= now - 86400][-288:][::-1],
                changes=changes[-200:][::-1])


def log_and_publish(row):
    now = row['at']
    today = dt.datetime.fromtimestamp(now, dt.timezone.utc).date()
    filename = LOG / (today.isoformat() + '.jsonl')
    with filename.open('a') as out:
        print(json.dumps(row, separators=(',', ':')), file=out, flush=True)
        os.fsync(out.fileno())
    rows = []
    for path in sorted(LOG.glob('????-??-??.jsonl')):
        if path.stem < (today - dt.timedelta(days=29)).isoformat():
            path.unlink()
            continue
        with path.open() as src:
            for line in src:
                try:
                    rows.append(json.loads(line))
                except ValueError:
                    print('Malformed local check skipped', file=sys.stderr)
    report = history(rows, now)
    failed = [key for key, ok in row['checks'].items() if not ok]
    print('Checks:', len(row['checks']), 'Issues:', ','.join(failed) or 'none', flush=True)
    if run(*SSH, 'rocky9', PUBLISH, data=json.dumps(report).encode()) is None:
        sys.exit('Local log saved. Publishing failed.')


if __name__ == '__main__':
    log_and_publish(collect())

