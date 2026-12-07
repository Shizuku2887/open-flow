import { createRouter, createWebHistory } from 'vue-router'
import MainLayout from '../layouts/MainLayout.vue'
import AuthLayout from '@/layouts/AuthLayout.vue'
import axios from 'axios'
import { useAuthStore } from '@/stores/auth.ts'

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    {
      path: '/',
      name: 'main',
      component: MainLayout,
    },
    {
      path: '/login',
      name: 'login',
      component: AuthLayout,
    },
  ],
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

    return { name: 'login' }
  }
})

export default router
