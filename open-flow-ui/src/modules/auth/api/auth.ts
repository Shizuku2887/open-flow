import { http } from "@/api/http"
import type { Credentials, LoginResponse } from "../types/auth"
import { useAuthStore } from "@/stores/auth"
import type { ApiResponse } from "@/api/response"
import router from "@/router"

export async function handleSubmit(
    username: string,
    password: string
) {
    const data: Credentials = { username, password }

    const response = await http.post('/auth/login', data)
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