import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { getCurrentUser } from '@/api/auth'
import type { ApiResponse } from '@/api/response'
import type { LoginResponse, Permission, User } from '@/modules/auth/types/auth'

export const useAuthStore = defineStore('auth', () => {
  const initialized = ref(false)
  const isAuthenticated = ref(false)
  const user = ref<User | null>(null)
  const permission = ref<Permission[] | null>(null)

  /** 管理员 = 拥有 restricted.read（superusers 组） */
  const isAdmin = computed(() => {
    const list = permission.value
    if (!list) return false
    return list.some((p) => p && p.name === 'restricted.read')
  })

  async function checkAuth() {
    if (initialized.value) {
      return
    }

    try {
      const res = (await getCurrentUser()) as ApiResponse<LoginResponse>
      if (res && res.code === 200 && res.data) {
        user.value = res.data.user
        permission.value = res.data.permission
        isAuthenticated.value = true
      } else {
        user.value = null
        permission.value = null
        isAuthenticated.value = false
      }
    } catch (error) {
      user.value = null
      permission.value = null
      isAuthenticated.value = false
    } finally {
      initialized.value = true
    }
  }

  function setUser(data: User) {
    user.value = data
    isAuthenticated.value = true
    initialized.value = true
  }

  function setPermissions(data: Permission[]) {
    permission.value = data
  }

  function getUser() {
    return user.value
  }

  function getPermission() {
    return permission.value
  }

  function logout() {
    user.value = null
    permission.value = null
    isAuthenticated.value = false
    initialized.value = true
  }

  return {
    initialized,
    isAuthenticated,
    user,
    permission,
    isAdmin,
    checkAuth,
    setUser,
    getUser,
    setPermissions,
    getPermission,
    logout,
  }
})