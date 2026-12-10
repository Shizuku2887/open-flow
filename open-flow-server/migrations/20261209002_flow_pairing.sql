-- 设备匹配：后台生成 6 位匹配码，手机用设备 token 认领，认领后设备归属该后台账号。
alter table flow_devices add column user_id integer;

create table if not exists flow_pairings (
    id integer primary key autoincrement,
    code text not null,
    user_id integer not null,
    status text not null default 'pending',   -- pending | claimed
    device_id text,
    created_at integer not null,
    expires_at integer not null,
    claimed_at integer
);

create index if not exists idx_flow_pairings_code on flow_pairings (code, status);
create index if not exists idx_flow_pairings_user on flow_pairings (user_id);