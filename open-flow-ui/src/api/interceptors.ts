import axios from 'axios'
import type { Router } from 'vue-router'
import { http } from './http'

/**
 * 初始化状态的最小依赖：只需要「重新确认」和「跳到引导页」两件事。
 * 用结构化类型拿进来，避免 api 层反过来 import store / router。
 */
export interface SetupGate {
  readonly needsSetup: boolean
  invalidate: () => void
  ensure: (force?: boolean) => Promise<void>
}

/**
 * 全局兜底：后端用 409（code 40900）表示「初始化状态变了」。
 * 典型场景是页面开着、库被重置/别人抢先完成了初始化 —— 这时重新确认一次
 * 初始化状态，该进引导页就进引导页，而不是甩一个看不懂的错误。
 */
export function installSetupConflictInterceptor(options: { router: Router; setup: SetupGate }) {
  const { router, setup } = options

  http.interceptors.response.use(
    (response) => response,
    async (error: unknown) => {
      if (axios.isAxiosError(error)) {
        const status = error.response?.status
        const code = (error.response?.data as { code?: number } | undefined)?.code
        if (status === 409 || code === 40900) {
          try {
            setup.invalidate()
            await setup.ensure(true)
            if (setup.needsSetup && router.currentRoute.value.name !== 'setup') {
              await router.replace({ name: 'setup' })
            }
          } catch {
            /* 兜底逻辑失败不要盖住真正的错误 */
          }
        }
      }
      return Promise.reject(error)
    },
  )
}
