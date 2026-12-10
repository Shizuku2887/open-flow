# server/web

OpenFlow 后台网页：Vue 3 + TypeScript + Vite + Tailwind，连的是 `../backend`（Rust）的 HTTP 接口与 WebSocket 推送。
接口地址来自 `.env.development` / `.env.production` 的 `VITE_API_BASE_URL`（默认 `http://localhost:3322/api`）。

## 目录约定

按功能模块切，`modules/<模块>` 内部自持 api / types / views / stores / components / layouts：

```
src/
├── api/                # 只放 HTTP 基础设施：axios 实例、统一响应类型、全局拦截器
├── assets/             # 全局样式、logo
├── components/         # 跨模块共享组件（AppFooterView：登录页/引导页共用底栏）
├── config/             # 运行时配置（读 import.meta.env）
├── layouts/            # 应用外壳：MainLayout（侧栏 + 内容区）
├── modules/
│   ├── auth/           #   登录、登出、登录态 store、AuthLayout
│   ├── flow/           #   流转域：首页接续（FlowView）、设备管理、设备匹配、实时推送 store、LiveBadge
│   ├── settings/       #   设置页（账号信息、后端连通性、退出登录）
│   ├── setup/          #   初始化引导：状态 store、SetupLayout
│   └── user/           #   用户管理（仅管理员）
├── router/             # 路由表 + 全局守卫（初始化状态 → 登录态 → 管理员）
├── App.vue
└── main.ts
```

各模块的结构一致：`api/`（请求）、`types/`（数据结构）、`views/`（页面）、`stores/`（Pinia）、
`components/`（只在本模块用的组件）、`layouts/`（本模块页面的外壳）。用不到的目录就不建。

## 放代码的规矩

| 要做的事 | 放哪 |
| --- | --- |
| 调一个后端接口 | `modules/<模块>/api/`：只发请求 + 翻译错误，不写 store、不跳路由 |
| 页面/接口用到的类型 | `modules/<模块>/types/`（后端 snake_case 在这一层转 camelCase） |
| 页面 | `modules/<模块>/views/` |
| 跨页面共享的状态 | `modules/<模块>/stores/`（Pinia setup store，state 里放 getter，动作里放请求编排） |
| 只在本模块用的组件、布局 | `modules/<模块>/components/`、`modules/<模块>/layouts/` |
| 跨模块复用的组件 | `components/` |
| 应用外壳与导航 | `layouts/MainLayout.vue` |
| axios 实例、统一响应、全局拦截器 | `api/`（不放具体业务接口） |

三条硬规矩：

1. `api/` 不写状态、不跳路由。登录接口只返回账号与权限，写 store 由 store 做，跳转由页面做 ——
   否则会出现 `api → store → api` 的环（登录态 store 本身要调 `/auth/me`）。
2. 模块只通过别的模块的 `api/` / `types/` / `stores/` 公开导出协作，不直接 import 别人的 `views/`。
3. 模块按领域切，不按 URL 切：设备管理、设备匹配打的是 `/api/flow/devices`、`/api/flow/pairings`，
   和设备状态共用同一个 `FlowState` 模型，因此都归 `modules/flow`（路由仍是 `/devices`、`/devices/match`）。

## 起服务

```bash
npm install
npm run dev      # http://localhost:2233（后端要先在 3322 起来）
npm run build    # vue-tsc 类型检查 + vite 构建
```

首次打开会自动跳 `/setup`（后端库里还没有管理员时），设完密码再回登录页。