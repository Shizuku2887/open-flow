<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  AlertCircle,
  ArrowLeft,
  ArrowRight,
  Check,
  CheckCircle2,
  Eye,
  EyeOff,
  KeyRound,
  LoaderCircle,
  Lock,
  ShieldCheck,
  UserRound,
} from 'lucide-vue-next'
import { SetupConflictError, submitSetup } from '../api/setup'
import type { SetupStep } from '../types/setup'
import { useSetupStore } from '@/stores/setup'
import { useAuthStore } from '@/stores/auth'

const router = useRouter()
const route = useRoute()
const setup = useSetupStore()
const auth = useAuthStore()

const steps: SetupStep[] = [
  { key: 'account', label: '管理员账号', hint: '指定谁来管理这个项目' },
  { key: 'password', label: '设置密码', hint: '为管理员设置登录密码' },
  { key: 'done', label: '完成', hint: '初始化完成' },
]

const step = ref(0)
const username = ref('')
const password = ref('')
const confirm = ref('')
const showPassword = ref(false)
const busy = ref(false)
const error = ref('')
const conflict = ref(false)
const doneUsername = ref('')

/** 已经有管理员账号时，用户名不允许改：只更新密码 */
const usernameLocked = computed(() => setup.adminExists)

const usernameProblem = computed(() => {
  if (usernameLocked.value) return ''
  const name = username.value.trim()
  const min = setup.usernameMinLength
  const max = setup.usernameMaxLength
  if (name.length < min) return `用户名至少 ${min} 个字符`
  if (name.length > max) return `用户名最多 ${max} 个字符`
  if (!/^[A-Za-z0-9_.-]+$/.test(name)) return '用户名只能包含字母、数字、_ - .'
  return ''
})

// 密码只卡长度，字符类型不限制（纯数字也放行）
const rules = computed(() => [
  {
    key: 'length',
    ok: Array.from(password.value).length >= setup.passwordMinLength,
    label: `至少 ${setup.passwordMinLength} 位`,
  },
  {
    key: 'match',
    ok: confirm.value.length > 0 && confirm.value === password.value,
    label: '两次输入一致',
  },
])

const passwordOk = computed(() => rules.value.every((r) => r.ok))

/** 只标真正出问题的那一格：密码看长度，确认框看是否一致 */
const passwordInvalid = computed(
  () => !!password.value && Array.from(password.value).length < setup.passwordMinLength,
)
const confirmInvalid = computed(() => !!confirm.value && confirm.value !== password.value)

const fieldClass = (invalid: boolean) =>
  [
    'frost h-10 w-full rounded-2xl border bg-slate-100/60 text-sm text-slate-800 caret-blue-600 shadow-[0_12px_30px_-24px_rgba(15,23,42,0.45)] backdrop-blur-2xl backdrop-saturate-150 transition-colors duration-200 outline-none placeholder:text-slate-400 focus:border-blue-500/60 focus:bg-white/85 focus:ring-4 focus:ring-blue-500/12',
    invalid ? 'border-rose-300/80' : 'border-white/70',
  ].join(' ')

function goNext() {
  error.value = ''
  if (usernameProblem.value) {
    error.value = usernameProblem.value
    return
  }
  step.value = 1
}

function goBack() {
  error.value = ''
  step.value = 0
}

async function finish() {
  if (busy.value) return
  error.value = ''
  if (usernameProblem.value) {
    step.value = 0
    error.value = usernameProblem.value
    return
  }
  if (Array.from(password.value).length < setup.passwordMinLength) {
    error.value = `密码至少 ${setup.passwordMinLength} 位`
    return
  }
  if (confirm.value !== password.value) {
    error.value = '两次输入的密码不一致'
    return
  }

  busy.value = true
  try {
    const result = await submitSetup({
      username: username.value.trim(),
      password: password.value,
    })
    auth.setUser(result.user)
    auth.setPermissions(result.permission || [])
    setup.markConfigured()
    doneUsername.value = result.user.username
    password.value = ''
    confirm.value = ''
    step.value = 2
  } catch (e) {
    if (e instanceof SetupConflictError) {
      conflict.value = true
      setup.markConfigured()
    }
    error.value = e instanceof Error ? e.message : '初始化失败，请稍后再试'
  } finally {
    busy.value = false
  }
}

async function enterConsole() {
  const next = route.query.next
  const target = typeof next === 'string' && next.startsWith('/') && !next.startsWith('/setup') ? next : '/'
  await router.replace(target)
}

async function goLogin() {
  await router.replace({ name: 'login' })
}

onMounted(async () => {
  await setup.ensure()
  if (!setup.needsSetup) {
    // 已经初始化过了：引导页没有意义，放回登录
    await router.replace({ name: 'login' })
    return
  }
  username.value = setup.suggestedUsername
})
</script>

<template>
  <div class="relative isolate flex flex-1 self-stretch items-center justify-center overflow-hidden bg-white px-6 py-12">
    <!-- 背景光：玻璃需要背后有颜色 -->
    <div class="pointer-events-none absolute inset-0 overflow-hidden">
      <div class="blob top-[12%] left-[12%] size-96 bg-sky-300/55"></div>
      <div class="blob top-[36%] right-[8%] size-88 bg-indigo-300/45"></div>
      <div class="blob bottom-[6%] left-[34%] size-104 bg-cyan-200/50"></div>
    </div>

    <div class="relative flex w-full max-w-[420px] flex-col items-center">
      <img src="@/assets/logo_with_text.png" alt="OpenFlow" class="h-16 w-auto select-none" />

      <!-- 步骤条 -->
      <ol class="mt-8 flex w-full items-center justify-center gap-1.5" aria-label="初始化步骤">
        <li v-for="(s, i) in steps" :key="s.key" class="flex items-center gap-1.5">
          <span
            class="flex size-6 items-center justify-center rounded-full text-[11px] font-medium transition-colors duration-300"
            :class="
              i < step
                ? 'bg-emerald-500 text-white'
                : i === step
                  ? 'bg-blue-600 text-white shadow-[0_6px_18px_-8px_rgba(37,99,235,0.85)]'
                  : 'bg-slate-200/70 text-slate-500'
            "
          >
            <Check v-if="i < step" class="size-3.5" />
            <template v-else>{{ i + 1 }}</template>
          </span>
          <span
            class="text-[11px] whitespace-nowrap transition-colors duration-300"
            :class="i === step ? 'font-medium text-slate-900' : i < step ? 'text-slate-500' : 'text-slate-400'"
          >
            {{ s.label }}
          </span>
          <span v-if="i < steps.length - 1" class="mx-1 h-px w-4 bg-slate-200"></span>
        </li>
      </ol>

      <!-- 卡片 -->
      <div
        class="frost mt-6 w-full rounded-3xl border border-white/70 bg-white/55 px-6 py-6 shadow-[0_30px_70px_-52px_rgba(15,23,42,0.6)] backdrop-blur-2xl backdrop-saturate-150"
      >
        <Transition name="step" mode="out-in">
          <!-- 1. 管理员账号 -->
          <form v-if="step === 0" key="account" class="flex flex-col" novalidate @submit.prevent="goNext">
            <h1 class="text-sm font-semibold text-slate-900">设置管理员账号</h1>
            <p class="mt-1.5 text-xs leading-5 text-slate-500">
              第一次启动 OpenFlow 需要指定项目管理员：它拥有
              <code class="rounded bg-slate-100/90 px-1 py-0.5 font-mono text-[11px] text-slate-600">restricted.read</code>
              权限，负责用户、设备与流转的日常管理。
            </p>

            <div
              v-if="error"
              role="alert"
              aria-live="polite"
              class="mt-4 flex items-start gap-2 rounded-2xl border border-rose-200/80 bg-rose-50/85 px-3.5 py-2.5 text-xs leading-5 text-rose-600 shadow-[0_12px_30px_-26px_rgba(225,29,72,0.8)] backdrop-blur"
            >
              <AlertCircle class="mt-0.5 size-3.5 shrink-0" />
              <span>{{ error }}</span>
            </div>

            <label for="setup-username" class="mt-5 block text-xs text-slate-500">管理员用户名</label>
            <div class="group relative mt-1.5">
              <UserRound
                class="pointer-events-none absolute top-1/2 left-4 z-10 size-4 -translate-y-1/2 text-slate-400 transition-colors duration-200 group-focus-within:text-blue-500"
              />
              <input
                id="setup-username"
                v-model="username"
                type="text"
                name="username"
                autocomplete="username"
                spellcheck="false"
                :readonly="usernameLocked"
                :aria-invalid="usernameProblem ? 'true' : 'false'"
                :class="[fieldClass(!!usernameProblem), 'pr-4 pl-11', usernameLocked ? 'text-slate-500' : '']"
                placeholder="admin"
              />
            </div>

            <p
              v-if="usernameLocked"
              class="mt-2 flex items-start gap-1.5 text-[11px] leading-4 text-slate-500"
            >
              <ShieldCheck class="mt-0.5 size-3.5 shrink-0 text-sky-500" />
              检测到已有管理员账号，这一步只更新它的登录密码。
            </p>
            <p v-else class="mt-2 text-[11px] text-slate-400">
              {{ setup.usernameMinLength }}-{{ setup.usernameMaxLength }} 位，字母、数字或 _ - .
            </p>
            <p v-if="usernameProblem" class="mt-1 text-[11px] text-rose-500">{{ usernameProblem }}</p>

            <button
              type="submit"
              class="mt-6 inline-flex h-10 w-full items-center justify-center gap-2 rounded-2xl bg-blue-600 text-sm font-medium tracking-wide text-white transition-colors duration-200 outline-none hover:bg-blue-700 focus-visible:ring-4 focus-visible:ring-blue-500/25 active:bg-blue-800"
            >
              下一步
              <ArrowRight class="size-4" />
            </button>
          </form>

          <!-- 2. 设置密码 -->
          <form v-else-if="step === 1" key="password" class="flex flex-col" novalidate @submit.prevent="finish">
            <h1 class="text-sm font-semibold text-slate-900">设置管理员密码</h1>
            <p class="mt-1.5 text-xs leading-5 text-slate-500">
              这个密码就是登录 OpenFlow 后台的口令。
            </p>

            <div
              v-if="error"
              role="alert"
              aria-live="polite"
              class="mt-4 flex items-start gap-2 rounded-2xl border border-rose-200/80 bg-rose-50/85 px-3.5 py-2.5 text-xs leading-5 text-rose-600 shadow-[0_12px_30px_-26px_rgba(225,29,72,0.8)] backdrop-blur"
            >
              <AlertCircle class="mt-0.5 size-3.5 shrink-0" />
              <span>{{ error }}</span>
            </div>

            <label for="setup-password" class="mt-5 block text-xs text-slate-500">管理员密码</label>
            <div class="group relative mt-1.5">
              <Lock
                class="pointer-events-none absolute top-1/2 left-4 z-10 size-4 -translate-y-1/2 text-slate-400 transition-colors duration-200 group-focus-within:text-blue-500"
              />
              <input
                id="setup-password"
                v-model="password"
                :type="showPassword ? 'text' : 'password'"
                name="password"
                autocomplete="new-password"
                aria-label="管理员密码"
                placeholder="请输入管理员密码"
                class="pr-12 pl-11"
                :class="fieldClass(passwordInvalid)"
              />
              <button
                type="button"
                class="absolute top-1/2 right-2.5 z-10 flex size-8 -translate-y-1/2 items-center justify-center rounded-xl text-slate-400 transition-colors duration-200 hover:bg-white/70 hover:text-slate-600 group-focus-within:text-blue-500"
                :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                @click="showPassword = !showPassword"
              >
                <EyeOff v-if="showPassword" class="size-4" />
                <Eye v-else class="size-4" />
              </button>
            </div>

            <label for="setup-confirm" class="mt-4 block text-xs text-slate-500">确认密码</label>
            <div class="group relative mt-1.5">
              <KeyRound
                class="pointer-events-none absolute top-1/2 left-4 z-10 size-4 -translate-y-1/2 text-slate-400 transition-colors duration-200 group-focus-within:text-blue-500"
              />
              <input
                id="setup-confirm"
                v-model="confirm"
                :type="showPassword ? 'text' : 'password'"
                name="confirm"
                autocomplete="new-password"
                aria-label="确认密码"
                placeholder="再次输入密码"
                class="pr-4 pl-11"
                :class="fieldClass(confirmInvalid)"
              />
            </div>

            <!-- 规则：只有长度和一致性 -->
            <ul class="mt-2.5 flex flex-wrap gap-x-4 gap-y-1.5">
              <li
                v-for="r in rules"
                :key="r.key"
                class="flex items-center gap-1.5 text-[11px] transition-colors duration-200"
                :class="r.ok ? 'text-emerald-600' : 'text-slate-400'"
              >
                <span
                  class="flex size-3 items-center justify-center rounded-full transition-colors duration-200"
                  :class="r.ok ? 'bg-emerald-100' : 'border border-slate-300'"
                >
                  <Check v-if="r.ok" class="size-2.5" />
                </span>
                {{ r.label }}
              </li>
            </ul>

            <div class="mt-6 flex gap-2">
              <button
                type="button"
                class="inline-flex h-10 items-center justify-center gap-1.5 rounded-2xl border border-white/70 bg-white/60 px-4 text-sm font-medium text-slate-600 transition-colors duration-200 outline-none hover:bg-white/85 focus-visible:ring-4 focus-visible:ring-slate-300/30"
                @click="goBack"
              >
                <ArrowLeft class="size-4" />
                上一步
              </button>
              <button
                type="submit"
                :disabled="busy || !passwordOk"
                class="inline-flex h-10 flex-1 items-center justify-center gap-2 rounded-2xl bg-blue-600 text-sm font-medium tracking-wide text-white transition-colors duration-200 outline-none hover:bg-blue-700 focus-visible:ring-4 focus-visible:ring-blue-500/25 active:bg-blue-800 disabled:cursor-not-allowed disabled:bg-blue-500/60"
              >
                <LoaderCircle v-if="busy" class="size-4 animate-spin" />
                {{ busy ? '初始化中…' : '完成初始化' }}
              </button>
            </div>
          </form>

          <!-- 3. 完成 -->
          <div v-else key="done" class="flex flex-col items-center text-center">
            <div
              class="flex size-14 items-center justify-center rounded-full bg-emerald-50 text-emerald-500 shadow-[0_18px_40px_-30px_rgba(16,185,129,0.9)]"
            >
              <CheckCircle2 class="size-7" />
            </div>
            <h1 class="mt-4 text-base font-semibold text-slate-900">初始化完成</h1>
            <p class="mt-1.5 text-xs leading-5 text-slate-500">
              管理员
              <span class="font-medium text-slate-700">{{ doneUsername || username }}</span>
              的登录密码已设置。
            </p>
            <p class="mt-0.5 text-[11px] leading-5 text-slate-400">
              <template v-if="!conflict">已自动登录，现在可以进入控制台。</template>
              <template v-else>请用刚设置的密码重新登录。</template>
            </p>

            <button
              type="button"
              class="mt-6 inline-flex h-10 w-full items-center justify-center gap-2 rounded-2xl bg-blue-600 text-sm font-medium tracking-wide text-white transition-colors duration-200 outline-none hover:bg-blue-700 focus-visible:ring-4 focus-visible:ring-blue-500/25 active:bg-blue-800"
              @click="conflict ? goLogin() : enterConsole()"
            >
              {{ conflict ? '去登录' : '进入控制台' }}
              <ArrowRight class="size-4" />
            </button>
          </div>
        </Transition>
      </div>

      <p class="mt-4 max-w-[420px] text-center text-[11px] leading-4 text-slate-400">
        初始化引导只会出现一次；之后要改密码，登录后到 设置 · 用户管理 里重置。
      </p>
    </div>
  </div>
</template>

<style scoped>
/* 磨砂颗粒：给玻璃一点细微的漫反射噪声 */
.frost {
  background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='140' height='140'%3E%3Cfilter id='n'%3E%3CfeTurbulence type='fractalNoise' baseFrequency='0.85' numOctaves='3' stitchTiles='stitch'/%3E%3CfeColorMatrix type='saturate' values='0'/%3E%3C/filter%3E%3Crect width='140' height='140' filter='url(%23n)' opacity='0.055'/%3E%3C/svg%3E");
  background-size: 140px 140px;
  background-repeat: repeat;
}

.blob {
  position: absolute;
  border-radius: 9999px;
  filter: blur(92px);
  will-change: transform;
  animation: setup-drift 22s ease-in-out infinite;
}

.blob:nth-child(2) {
  animation-delay: -7s;
}

.blob:nth-child(3) {
  animation-delay: -14s;
}

@keyframes setup-drift {
  0%,
  100% {
    transform: translate3d(0, 0, 0) scale(1);
  }

  50% {
    transform: translate3d(2.25rem, -1.5rem, 0) scale(1.08);
  }
}

/* 步骤切换 */
.step-enter-active,
.step-leave-active {
  transition:
    opacity 0.2s ease,
    transform 0.2s ease;
}

.step-enter-from {
  opacity: 0;
  transform: translateY(6px);
}

.step-leave-to {
  opacity: 0;
  transform: translateY(-6px);
}

@media (prefers-reduced-motion: reduce) {
  .blob {
    animation: none;
  }

  .step-enter-active,
  .step-leave-active {
    transition: none;
  }
}
</style>
