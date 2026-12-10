"""把本地 shell 脚本传到 OpenWrt 并执行（避免 Windows→ssh 的引号地狱）。

用法: python tools/router_run.py <local_script.sh> [timeout_sec]
"""
import os
import sys

import paramiko

host = os.environ.get("R_HOST", "192.168.8.1")
user = os.environ.get("R_USER", "root")
password = os.environ["R_PW"]
local = sys.argv[1]
timeout = int(sys.argv[2]) if len(sys.argv) > 2 else 60

client = paramiko.SSHClient()
client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
kwargs = dict(
    hostname=host,
    username=user,
    password=password,
    timeout=15,
    banner_timeout=15,
    auth_timeout=15,
    look_for_keys=False,
    allow_agent=False,
)
try:
    client.connect(**kwargs)
except Exception as first:
    kwargs["disabled_algorithms"] = {"pubkeys": ["rsa-sha2-512", "rsa-sha2-256"], "keys": []}
    try:
        client.connect(**kwargs)
    except Exception:
        raise first

remote = "/tmp/openflow_run.sh"
sftp = client.open_sftp()
with open(local, "rb") as fh:
    data = fh.read()
with sftp.file(remote, "wb") as fh:
    fh.write(data)
sftp.chmod(remote, 0o755)
sftp.close()

stdin, stdout, stderr = client.exec_command(f"sh {remote}", timeout=timeout)
out = stdout.read().decode("utf-8", "ignore")
err = stderr.read().decode("utf-8", "ignore")
client.close()

loud = os.path.join(os.path.dirname(os.path.abspath(local)), os.path.basename(local) + ".out.txt")
with open(loud, "w", encoding="utf-8") as fh:
    fh.write(out)
    if err.strip():
        fh.write("\n[stderr]\n" + err)
print(f"output -> {loud} ({len(out)} chars)")