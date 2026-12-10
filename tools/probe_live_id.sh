#!/bin/sh
# 找直播房间号在明文里的位置：cid / roomid / 路径段
timeout 15 tcpdump -i br-lan -s0 -A -l 'tcp' 2>/dev/null \
  | grep -a -o -E 'roomid[=:" ]+[0-9]{4,12}|cid=[0-9]{4,12}|/live-bvc/[0-9]+' \
  | sort | uniq -c | sort -rn | head -20
echo '--- done'