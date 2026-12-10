import axios from 'axios'
import { http } from "@/api/http"
import type { Credentials, LoginResponse } from "../types/auth"
import { useAuthStore } from "@/stores/auth"
import type { ApiResponse } from "@/api/response"
import router from "@/router"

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

export async function handleSubmit(
    username: string,
    password: string
) {
    const name = username.trim()
    if (!name || !password) {
        throw new Error('请输入用户名和密码')
    }

    const data: Credentials = { username: name, password }

    let response
    try {
        response = await http.post('/auth/login', data)
    } catch (e) {
        throw new Error(describeLoginError(e))
    }

    const loginResponse: ApiResponse<LoginResponse> = response.data

    if (loginResponse.code !== 200 || !loginResponse.data) {
        throw new Error(loginResponse.message || '登录失败')
    }

    const authStore = useAuthStore()

    authStore.setUser(loginResponse.data.user)
    authStore.setPermissions(loginResponse.data.permission)

    const next = router.currentRoute.value.query.next

    await router.replace(
        typeof next === 'string' ? next : '/'
    )
}