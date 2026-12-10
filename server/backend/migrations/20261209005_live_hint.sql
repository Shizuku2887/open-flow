-- 路由器抓包提示：把内网 IP 上观测到的直播间号补进 flow_states
create table if not exists flow_live_hints (
    ip       text primary key,
    room_id  integer not null,
    ts       integer not null,
    source   text
);