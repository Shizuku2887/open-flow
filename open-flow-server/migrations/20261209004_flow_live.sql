-- 直播：直播没有 bvid，主键是 room_id
alter table flow_states add column room_id integer;
alter table flow_takeovers add column room_id integer;

create index if not exists idx_flow_states_room on flow_states (room_id);