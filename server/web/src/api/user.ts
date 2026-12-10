import { http } from './http'
import type { ApiResponse } from './response'

export interface AdminUser {
  id: number
  username: string
  device_count: number
  permissions: string[]
  groups: string[]
  is_admin: boolean
}

export interface UserGroup {
  name: string
  permissions: string[]
}

async function unwrap<T>(p: Promise<{ data: ApiResponse<T> }>): Promise<T> {
  const { data } = await p
  if (data.code !== 200 || data.data == null) {
    throw new Error(data.message || '请求失败')
  }
  return data.data
}

/** 用户列表：只有管理员（restricted.read）能调用 */
export async function fetchUsers(): Promise<AdminUser[]> {
  const data = await unwrap<{ users: AdminUser[]; server_time: number }>(http.get('/users'))
  return data.users
}

/** 可选分组（含每组权限） */
export async function fetchGroups(): Promise<UserGroup[]> {
  const data = await unwrap<{ groups: UserGroup[] }>(http.get('/groups'))
  return data.groups
}

/** 新建用户 */
export async function createUser(input: {
  username: string
  password: string
  groups: string[]
}): Promise<void> {
  await unwrap<{ user: unknown }>(http.post('/users', input))
}

/** 改名 / 重置密码 / 改分组（只传需要的字段） */
export async function updateUser(
  id: number,
  patch: { username?: string; password?: string; groups?: string[] },
): Promise<void> {
  await unwrap<{ user: unknown }>(http.patch(`/users/${id}`, patch))
}

/** 删除用户（不能删自己，不能删最后一个管理员） */
export async function deleteUser(id: number): Promise<void> {
  await unwrap<{ deleted: boolean; id: number }>(http.delete(`/users/${id}`))
}