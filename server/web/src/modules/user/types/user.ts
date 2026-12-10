/** 用户管理（仅管理员）相关的数据结构 */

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