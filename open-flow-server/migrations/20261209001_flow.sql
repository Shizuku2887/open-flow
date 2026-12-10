-- 流转（OpenFlow）设备与状态表
-- 手机端通过设备 token 上报状态，B 端读取并触发接管。

create table if not exists flow_devices (
    id integer primary key autoincrement,
    device_id text not null unique,
    name text not null default '',
    model text,
    token text not null unique,
    created_at integer not null,
    last_seen_at integer
);

create table if not exists flow_states (
    device_id text primary key references flow_devices(device_id) on delete cascade,
    payload text not null,
    seq integer not null,
    ts real not null,
    bvid text,
    active integer not null default 0,
    updated_at integer not null
);

create index if not exists idx_flow_states_ts on flow_states (ts desc);
create index if not exists idx_flow_states_bvid on flow_states (bvid);

-- 待执行命令（目前只有 pause）。consumed_at 为空表示未取走。
create table if not exists flow_commands (
    id integer primary key autoincrement,
    device_id text not null,
    command text not null,
    created_at integer not null,
    consumed_at integer
);

create index if not exists idx_flow_commands_pending on flow_commands (device_id, consumed_at);