-- 去掉"路由器抓包补房间号"这套旁路：
-- 设备不再上报 lan_ip，服务端也不再按 IP 匹配提示，
-- 这张表连同 POST /api/flow/live-hints 一起下线。
drop table if exists flow_live_hints;