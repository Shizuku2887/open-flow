import { createRouter, createWebHistory } from 'vue-router'
import MainLayout from '../layouts/MainLayout.vue'
import AuthLayout from '@/layouts/AuthLayout.vue'
import { useAuthStore } from '@/stores/auth.ts'

const routes = [
  {
    path: '/',
    name: 'main',
    component: MainLayout,
    children: [
      
    ]
  },
  {
    path: '/login',
    name: 'login',
    component: AuthLayout,
  },
]

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: routes,
})

router.beforeEach(async (to,from) => {
  const authStore = useAuthStore()

  if (to.name !== 'login') {
    await authStore.checkAuth()

    if (!authStore.isAuthenticated) {
      return {
        name: 'login',
        query: { next: to.fullPath },
      }
    }

    return true
  }
})

export default router
