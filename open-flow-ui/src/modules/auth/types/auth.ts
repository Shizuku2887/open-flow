export interface Credentials {
    username: string,
    password: string
}

export interface User {
    id: number,
    username: string
}

export interface Permission {
    name: string
}

export interface LoginResponse {
    user: User,
    permission: Permission[]
}