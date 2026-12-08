import { defineStore } from 'pinia'
import { ref } from 'vue'
import { getCurrentUser } from '@/api/auth'

export const useAuthStore = defineStore('auth', () => {
  const initialized = ref(false)
  const isAuthenticated = ref(false)
  const user = ref(null)
  const permission = ref(null)

  async function checkAuth() {
    if (initialized.value) {
      return
    }

    try {
      user.value = await getCurrentUser()
      isAuthenticated.value = true
    } catch (error) {
      user.value = null
      isAuthenticated.value = false
    } finally {
      initialized.value = true
    }
  }

  function setUser(data: any) {
    user.value = data
    isAuthenticated.value = true
    initialized.value = true
  }

  function setPermissions(data: any) {
    permission.value = data
  }

  function getUser() {
    return user.value
  }

  function getPermission(){
    return permission.value
  }

  function logout() {
    user.value = null
    isAuthenticated.value = false
    initialized.value = true
  }

  return {
    initialized,
    isAuthenticated,
    user,
    permission,
    checkAuth,
    setUser,
    getUser,
    setPermissions,
    getPermission,
    logout,
  }
})