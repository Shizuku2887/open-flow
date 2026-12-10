import axios from 'axios'
import { http } from '@/api/http'
import type { ApiResponse } from '@/api/response'
import type { Credentials, LoginResponse } from '../types/auth'

/** 把登录接口的各种失败翻译成人话 */
function describeLoginError(e: unknown): string {
  if (axios.isAxiosError(e)) {
    if (e.response?.status === 401) return '用户名或密码不正确'
    if (e.response?.status === 403) return '该账号被拒绝登录'
    if (!e.response) return '无法连接后端，请确认服务已启动、地址正确'
    const body = e.response.data as ApiResponse<unknown> | undefined
    if (body && typeof body.message === 'string' && body.message) {
      return body.message
    }
    return `登录失败（HTTP ${e.response.status}）`
  }
  return e instanceof Error ? e.message : '登录失败，请稍后再试'
}

/**
 * 登录。
 * 只发请求、不碰 store 和路由：状态写入由 store 负责，跳转由页面负责。
 */
export async function login(credentials: Credentials): Promise<LoginResponse> {
  let response
  try {
    response = await http.post('/auth/login', credentials)
  } catch (e) {
    throw new Error(describeLoginError(e))
  }

  const body = response.data as ApiResponse<LoginResponse>
  if (!body || body.code !== 200 || !body.data) {
    throw new Error(body?.message || '登录失败')
  }
  return body.data
}

/** 当前登录态；没登录（401）时返回 null，由调用方决定怎么展示 */
export async function fetchCurrentUser(): Promise<LoginResponse | null> {
  let response
  try {
    response = await http.get('/auth/me')
  } catch {
    return null
  }

  const body = response.data as ApiResponse<LoginResponse>
  if (!body || body.code !== 200 || !body.data) return null
  return body.data
}

/**
 * 登出：后端会清掉会话并 302 到 /login。
 * 浏览器会自动跟随这个跳转，落地页不是我们要的 JSON，所以失败一律忽略。
 */
export async function logout(): Promise<void> {
  try {
    await http.get('/auth/logout')
  } catch {
    /* 后端不可达也要让前端登出 */
  }
}