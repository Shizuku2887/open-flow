#!/bin/sh
# 在 OpenWrt 上抓明文 HTTP 里的直播房间号，上报给 open-flow-server。
# 每 10 秒一个窗口，取窗口内出现次数最多的 cid（正在播的那路），连同源 IP 一起 POST。
BACKEND="${BACKEND:-http://192.168.8.245:3322}"
IFACE="${IFACE:-br-lan}"
LOG="/tmp/openflow-hint.log"

while true; do
  line=$(timeout 10 tcpdump -n -i "$IFACE" -s0 -A -l -e 'tcp port 80' 2>/dev/null \
    | awk '
        /ethertype IPv4/ {
          if (match($0, /[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+ >/)) {
            s = substr($0, RSTART, RLENGTH - 2);
            n = split(s, p, ".");
            cur = p[1] "." p[2] "." p[3] "." p[4];
          }
        }
        /cid=/ {
          if (match($0, /cid=[0-9]+/)) {
            c = substr($0, RSTART + 4, RLENGTH - 4);
            if (cur != "") print cur, c;
          }
        }' \
    | sort | uniq -c | sort -rn | head -1)

  if [ -n "$line" ]; then
    ip=$(echo "$line" | awk '{print $2}')
    cid=$(echo "$line" | awk '{print $3}')
    if [ -n "$ip" ] && [ -n "$cid" ]; then
      wget -q -O /dev/null \
        --post-data="{\"ip\":\"$ip\",\"room_id\":$cid,\"source\":\"router\"}" \
        --header="Content-Type: application/json" \
        "$BACKEND/api/flow/live-hints" 2>/dev/null
      echo "$(date +%H:%M:%S) $ip -> $cid" >> "$LOG"
      tail -n 200 "$LOG" > "$LOG.tmp" 2>/dev/null && mv "$LOG.tmp" "$LOG"
    fi
  fi
  sleep 2
done