/**
 * 初始化引导（首次设置管理员密码）相关的数据结构。
 * 后端字段是 snake_case，api 层负责转成这里的 camelCase。
 */
export interface SetupStatus {
    /** 是否需要走初始化引导（项目管理员还没配置密码） */
    needsSetup: boolean
    /** 是否已经存在管理员账号：存在则引导只改密码，不存在则新建 */
    adminExists: boolean
    /** 引导页默认填入的用户名 */
    suggestedUsername: string
    usernameMinLength: number
    usernameMaxLength: number
    passwordMinLength: number
    passwordMaxLength: number
}

export interface SetupPayload {
    username: string
    password: string
}

/** 引导页里的一步 */
export interface SetupStep {
    key: 'account' | 'password' | 'done'
    label: string
    hint: string
}
