"""把抓包脚本/init 脚本用 SFTP 传到 OpenWrt 并重启服务（避免 PowerShell 处理中文）。"""
import os
import sys
import time

import paramiko

host = os.environ.get("R_HOST", "192.168.8.1")
user = os.environ.get("R_USER", "root")
password = os.environ["R_PW"]

files = [
    (r"D:\RustProject\open-flow\tools\openflow-live-hint.sh", "/usr/bin/openflow-live-hint.sh", 0o755),
    (r"D:\RustProject\open-flow\tools\openflow-hint.init", "/etc/init.d/openflow-hint", 0o755),
]

client = paramiko.SSHClient()
client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
kwargs = dict(
    hostname=host, username=user, password=password,
    timeout=15, banner_timeout=15, auth_timeout=15,
    look_for_keys=False, allow_agent=False,
)
try:
    client.connect(**kwargs)
except Exception as first:
    kwargs["disabled_algorithms"] = {"pubkeys": ["rsa-sha2-512", "rsa-sha2-256"], "keys": []}
    try:
        client.connect(**kwargs)
    except Exception:
        raise first

sftp = client.open_sftp()
for local, remote, mode in files:
    with open(local, "rb") as fh:
        data = fh.read()
    with sftp.file(remote, "wb") as fh:
        fh.write(data)
    sftp.chmod(remote, mode)
    print(f"uploaded {remote} ({len(data)} bytes, crlf={b'\\r\\n' in data})")
sftp.close()

cmds = [
    "/etc/init.d/openflow-hint enable",
    "/etc/init.d/openflow-hint restart",
    "sleep 3",
    "/etc/init.d/openflow-hint status",
    "ps w | grep -c '[o]penflow-live-hint'",
    "tail -n 5 /tmp/openflow-hint.log 2>/dev/null || echo '(no log yet)'",
]
for cmd in cmds:
    stdin, stdout, stderr = client.exec_command(cmd, timeout=40)
    out = stdout.read().decode("utf-8", "ignore").strip()
    err = stderr.read().decode("utf-8", "ignore").strip()
    print(f"$ {cmd}")
    if out:
        print(out)
    if err:
        print("[err]", err)
client.close()