import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { fetchSetupStatus } from '@/modules/setup/api/setup'
import type { SetupStatus } from '@/modules/setup/types/setup'

/**
 * unknown     还没问过后端
 * checking    正在问
 * needed      项目管理员还没配置 → 强制进引导页
 * configured  已经配置过 → 正常走登录
 * unavailable 后端不可达 → 不拦人，让登录页自己去报错
 */
type SetupPhase = 'unknown' | 'checking' | 'needed' | 'configured' | 'unavailable'

/** 后端不可达时的重试间隔，避免每次跳转都打一次空请求 */
const RETRY_AFTER_MS = 4000

export const useSetupStore = defineStore('setup', () => {
  const phase = ref<SetupPhase>('unknown')
  const status = ref<SetupStatus | null>(null)
  const error = ref('')

  const needsSetup = computed(() => phase.value === 'needed')
  const adminExists = computed(() => status.value?.adminExists === true)
  const suggestedUsername = computed(() => status.value?.suggestedUsername || 'admin')
  const usernameMinLength = computed(() => status.value?.usernameMinLength ?? 3)
  const usernameMaxLength = computed(() => status.value?.usernameMaxLength ?? 32)
  const passwordMinLength = computed(() => status.value?.passwordMinLength ?? 6)
  const passwordMaxLength = computed(() => status.value?.passwordMaxLength ?? 128)

  let inflight: Promise<void> | null = null
  let attemptedAt = 0

  async function refresh() {
    phase.value = 'checking'
    attemptedAt = Date.now()
    try {
      status.value = await fetchSetupStatus()
      error.value = ''
      phase.value = status.value.needsSetup ? 'needed' : 'configured'
    } catch (e) {
      // 读不到状态就当作「不拦人」，登录页会把连接错误讲清楚
      status.value = null
      error.value = e instanceof Error ? e.message : '读取初始化状态失败'
      phase.value = 'unavailable'
    }
  }

  /** 路由守卫用：能复用缓存就不重复请求 */
  async function ensure(force = false) {
    if (inflight) {
      await inflight
      return
    }
    if (!force) {
      if (phase.value === 'needed' || phase.value === 'configured') return
      if (phase.value === 'unavailable' && Date.now() - attemptedAt < RETRY_AFTER_MS) return
    }

    inflight = refresh().finally(() => {
      inflight = null
    })
    await inflight
  }

  /** 引导页提交成功后调用，后续跳转就不用再问后端 */
  function markConfigured() {
    phase.value = 'configured'
    status.value = status.value ? { ...status.value, needsSetup: false, adminExists: true } : null
    error.value = ''
  }

  function invalidate() {
    phase.value = 'unknown'
    status.value = null
  }

  return {
    phase,
    status,
    error,
    needsSetup,
    adminExists,
    suggestedUsername,
    usernameMinLength,
    usernameMaxLength,
    passwordMinLength,
    passwordMaxLength,
    ensure,
    refresh,
    markConfigured,
    invalidate,
  }
})
