-- 公用设备 + 接管确认
alter table flow_devices add column shared integer not null default 0;

create table if not exists flow_takeovers (
    id integer primary key autoincrement,
    bvid text not null,
    from_device_id text not null,
    target_device_id text not null,
    user_id integer,
    status text not null default 'pending',   -- pending | approved | rejected | expired
    created_at integer not null,
    expires_at integer not null,
    resolved_at integer
);

create index if not exists idx_flow_takeovers_target on flow_takeovers (target_device_id, status);
create index if not exists idx_flow_takeovers_user on flow_takeovers (user_id, status);