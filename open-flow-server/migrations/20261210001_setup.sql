-- 应用级键值设置。
-- 初始化引导（open-flow-ui 的 /setup）用它记录「管理员密码是否已经设置过」：
-- 没有 'admin_password_set' 这一行时，前端会强制进入初始化引导页。
create table if not exists app_settings (
    key text primary key,
    value text not null,
    updated_at real not null default 0
);
