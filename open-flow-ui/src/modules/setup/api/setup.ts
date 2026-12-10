import axios from 'axios'
import { http } from '@/api/http'
import type { ApiResponse } from '@/api/response'
import type { LoginResponse } from '@/modules/auth/types/auth'
import type { SetupPayload, SetupStatus } from '../types/setup'

/** 后端返回的原始状态（snake_case） */
interface RawSetupStatus {
    needs_setup?: boolean
    admin_exists?: boolean
    suggested_username?: string
    username_min_length?: number
    username_max_length?: number
    password_min_length?: number
    password_max_length?: number
}

/** 初始化已经做过：这时引导页应该把用户放去登录，而不是报一个看不懂的错 */
export class SetupConflictError extends Error {
    constructor(message: string) {
        super(message)
        this.name = 'SetupConflictError'
    }
}

function describeError(e: unknown, fallback: string): string {
    if (axios.isAxiosError(e)) {
        const status = e.response?.status
        const body = e.response?.data as ApiResponse<unknown> | undefined
        const serverMessage = body && typeof body.message === 'string' && body.message ? body.message : ''

        if (status === 409) return serverMessage || '初始化已经完成，请直接登录'
        if (serverMessage) return serverMessage
        if (!e.response) return '无法连接后端，请确认服务已启动、地址正确'
        return `${fallback}（HTTP ${status}）`
    }
    return e instanceof Error ? e.message : fallback
}

function isConflict(e: unknown): boolean {
    if (!axios.isAxiosError(e)) return false
    const body = e.response?.data as ApiResponse<unknown> | undefined
    return e.response?.status === 409 || body?.code === 40900
}

function toPositiveInt(value: unknown, fallback: number): number {
    return typeof value === 'number' && Number.isFinite(value) && value > 0 ? Math.floor(value) : fallback
}

/**
 * 读初始化状态。
 * 只有这个接口是「谁都能调」的：它决定前端要不要把用户拦到引导页。
 */
export async function fetchSetupStatus(): Promise<SetupStatus> {
    let response
    try {
        response = await http.get('/setup/status')
    } catch (e) {
        throw new Error(describeError(e, '读取初始化状态失败'))
    }

    const body = response.data as ApiResponse<RawSetupStatus>
    if (!body || body.code !== 200 || !body.data) {
        throw new Error(body?.message || '读取初始化状态失败')
    }

    const raw = body.data
    const suggested = typeof raw.suggested_username === 'string' ? raw.suggested_username.trim() : ''

    return {
        needsSetup: raw.needs_setup === true,
        adminExists: raw.admin_exists === true,
        suggestedUsername: suggested || 'admin',
        usernameMinLength: toPositiveInt(raw.username_min_length, 3),
        usernameMaxLength: toPositiveInt(raw.username_max_length, 32),
        passwordMinLength: toPositiveInt(raw.password_min_length, 6),
        passwordMaxLength: toPositiveInt(raw.password_max_length, 128),
    }
}

/**
 * 提交管理员账号密码。
 * 成功后后端会直接建立会话，返回的 data 和登录接口同构。
 */
export async function submitSetup(payload: SetupPayload): Promise<LoginResponse> {
    let response
    try {
        response = await http.post('/setup', payload)
    } catch (e) {
        const message = describeError(e, '初始化失败，请稍后再试')
        if (isConflict(e)) throw new SetupConflictError(message)
        throw new Error(message)
    }

    const body = response.data as ApiResponse<LoginResponse>
    if (!body || body.code !== 200 || !body.data) {
        throw new Error(body?.message || '初始化失败，请稍后再试')
    }

    return body.data
}
