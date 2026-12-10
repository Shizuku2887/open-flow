import os
import sys

import paramiko

host = os.environ.get("R_HOST", "192.168.8.1")
user = os.environ.get("R_USER", "root")
password = os.environ["R_PW"]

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
except paramiko.BadHostKeyException:
    raise
except Exception as first:
    # 老 dropbear 只支持 ssh-rsa / 老 KEX，放开限制重试一次
    kwargs["disabled_algorithms"] = {
        "pubkeys": ["rsa-sha2-512", "rsa-sha2-256"],
        "keys": [],
    }
    try:
        client.connect(**kwargs)
    except Exception:
        raise first

for cmd in sys.argv[1:]:
    print(f"$ {cmd}")
    stdin, stdout, stderr = client.exec_command(cmd, timeout=30)
    out = stdout.read().decode("utf-8", "ignore").strip()
    err = stderr.read().decode("utf-8", "ignore").strip()
    if out:
        print(out)
    if err:
        print("[stderr]", err)
    print()
client.close()