import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { fetchCurrentUser, login, logout } from '../api/auth'
import type { Credentials, LoginResponse, Permission, User } from '../types/auth'

/** 登录态。只做「状态 + 请求编排」，页面跳转由调用方决定。 */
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

  /** 登录 / 初始化成功后写入会话（后端返回的结构与登录同构） */
  function adopt(data: LoginResponse) {
    user.value = data.user
    permission.value = data.permission ?? []
    isAuthenticated.value = true
    initialized.value = true
  }

  function clear() {
    user.value = null
    permission.value = null
    isAuthenticated.value = false
    initialized.value = true
  }

  /** 路由守卫用：进程内只问一次后端 */
  async function checkAuth() {
    if (initialized.value) return

    try {
      const data = await fetchCurrentUser()
      if (data) adopt(data)
      else clear()
    } catch {
      clear()
    }
  }

  /** 登录：请求 + 写状态；成功后返回后端给的账号与权限 */
  async function signIn(credentials: Credentials): Promise<LoginResponse> {
    const username = credentials.username.trim()
    if (!username || !credentials.password) {
      throw new Error('请输入用户名和密码')
    }

    const data = await login({ username, password: credentials.password })
    adopt(data)
    return data
  }

  /** 退出：先让后端清会话，再清本地状态 */
  async function signOut() {
    await logout()
    clear()
  }

  return {
    initialized,
    isAuthenticated,
    user,
    permission,
    isAdmin,
    checkAuth,
    signIn,
    signOut,
    adopt,
  }
})