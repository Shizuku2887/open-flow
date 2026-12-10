import { createRouter, createWebHistory } from 'vue-router'
import MainLayout from '../layouts/MainLayout.vue'
import AuthLayout from '@/layouts/AuthLayout.vue'
import SetupLayout from '@/layouts/SetupLayout.vue'
import { useAuthStore } from '@/stores/auth.ts'
import { useSetupStore } from '@/stores/setup.ts'

const routes = [
  {
    path: '/',
    name: 'main',
    component: MainLayout,
    children: [
      {
        path: '',
        name: 'home',
        component: () => import('@/modules/home/views/HomeView.vue'),
      },
      {
        path: 'flow',
        redirect: '/',
      },
      {
        path: 'devices/match',
        name: 'device-match',
        component: () => import('@/modules/device/views/DeviceMatchView.vue'),
      },
      {
        path: 'devices',
        name: 'device-manage',
        component: () => import('@/modules/device/views/DeviceManageView.vue'),
      },
      {
        path: 'users',
        name: 'user-manage',
        component: () => import('@/modules/user/views/UserManageView.vue'),
        meta: { admin: true },
      },
      {
        path: 'settings',
        name: 'settings',
        component: () => import('@/modules/settings/views/SettingsView.vue'),
      },
    ]
  },
  {
    path: '/login',
    name: 'login',
    component: AuthLayout,
  },
  {
    // 初始化引导：只在项目管理员还没配置密码时可达
    path: '/setup',
    name: 'setup',
    component: SetupLayout,
  },
]

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: routes,
})

router.beforeEach(async (to,from) => {
  const authStore = useAuthStore()
  const setupStore = useSetupStore()

  // 管理员没配置密码时，什么都先别给看：一律先去初始化引导
  await setupStore.ensure()

  if (setupStore.needsSetup) {
    if (to.name === 'setup') return true
    return {
      name: 'setup',
      query: { next: to.fullPath },
    }
  }

  // 已经配置过了，引导页就没有意义，放回登录/首页
  if (to.name === 'setup') {
    await authStore.checkAuth()
    return authStore.isAuthenticated ? { name: 'home' } : { name: 'login' }
  }

  if (to.name !== 'login') {
    await authStore.checkAuth()

    if (!authStore.isAuthenticated) {
      return {
        name: 'login',
        query: { next: to.fullPath },
      }
    }

    // 用户管理只有管理员可进
    if (to.meta.admin && !authStore.isAdmin) {
      return { name: 'home' }
    }
  }

  return true
})

export default router
