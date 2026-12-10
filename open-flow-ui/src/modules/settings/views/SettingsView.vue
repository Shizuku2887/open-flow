<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  Activity,
  Boxes,
  Clock3,
  Copy,
  Globe,
  LogOut,
  Server,
  ShieldCheck,
  UserRound,
} from 'lucide-vue-next'
import { config } from '@/config'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const router = useRouter()

const backendState = ref<'idle' | 'checking' | 'online' | 'offline'>('idle')
const backendLatency = ref(0)
const copied = ref('')

const apiBase = computed(() => config.apiBaseUrl || '(未配置)')
const apiRoot = computed(() => (config.apiBaseUrl || '').replace(/\/api\/?$/, ''))
const frontendOrigin = computed(() => window.location.origin)
const mode = import.meta.env.MODE
const version = __APP_VERSION__
const buildTime = __APP_BUILD_TIME__

const permissions = computed(() => auth.permission || [])

function fmtTime(iso: string): string {
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  const pad = (n: number) => (n < 10 ? '0' + n : '' + n)
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

async function checkBackend() {
  if (!apiRoot.value) {
    backendState.value = 'offline'
    return
  }
  backendState.value = 'checking'
  const started = performance.now()
  try {
    const res = await fetch(apiRoot.value + '/healthz', { credentials: 'omit' })
    backendLatency.value = Math.round(performance.now() - started)
    backendState.value = res.ok ? 'online' : 'offline'
  } catch {
    backendState.value = 'offline'
  }
}

async function copyText(text: string, tag: string) {
  try {
    await navigator.clipboard.writeText(text)
    copied.value = tag
    setTimeout(() => {
      if (copied.value === tag) copied.value = ''
    }, 1500)
  } catch {
    copied.value = ''
  }
}

async function logout() {
  if (!window.confirm('确定退出登录？退出后需要重新输入账号密码。')) return
  try {
    await fetch(apiRoot.value + '/api/auth/logout', { credentials: 'include' })
  } catch {
    /* 后端不可达也要清本地会话 */
  }
  auth.logout()
  await router.replace({ name: 'login' })
}

onMounted(checkBackend)
</script>

<template>
  <div class="flex min-h-0 flex-col">
    <div class="flex flex-wrap items-end justify-between gap-3">
      <div>
        <h1 class="text-lg font-semibold text-slate-900">设置</h1>
        <p class="mt-1 text-sm text-slate-500">账号信息、应用信息与退出登录。</p>
      </div>
    </div>

    <div class="mt-6 grid gap-4 lg:grid-cols-2">
      <!-- 账号 -->
      <section
        class="rounded-[12px] border border-white/60 bg-white/55 p-5 shadow-[0_10px_30px_-24px_rgba(15,23,42,0.45)] backdrop-blur"
      >
        <div class="flex items-center gap-2">
          <UserRound class="size-4 text-blue-600" />
          <h2 class="text-sm font-semibold text-slate-900">当前账号</h2>
          <span
            v-if="auth.isAdmin"
            class="ml-auto inline-flex items-center gap-1 rounded-full bg-sky-50 px-2 py-0.5 text-[11px] text-sky-600"
          >
            <ShieldCheck class="size-3" />
            管理员
          </span>
        </div>

        <div class="mt-4 flex items-center gap-3">
          <div
            class="flex size-11 shrink-0 items-center justify-center rounded-full bg-gradient-to-br from-sky-400 to-blue-500 text-base font-semibold text-white"
          >
            {{ (auth.user?.username || '?').slice(0, 1).toUpperCase() }}
          </div>
          <div class="min-w-0">
            <p class="truncate text-sm font-medium text-slate-900">
              {{ auth.user?.username || '(未登录)' }}
            </p>
            <p class="font-mono text-[11px] text-slate-500">id: {{ auth.user?.id ?? '-' }}</p>
          </div>
        </div>

        <div class="mt-4">
          <p class="text-xs text-slate-500">权限</p>
          <div class="mt-1.5 flex flex-wrap gap-1.5">
            <span
              v-for="p in permissions"
              :key="p.name"
              class="rounded-full bg-slate-100 px-2 py-0.5 font-mono text-[11px] text-slate-600"
            >
              {{ p.name }}
            </span>
            <span v-if="permissions.length === 0" class="text-[11px] text-slate-400">无</span>
          </div>
        </div>

        <button
          class="mt-5 inline-flex w-full items-center justify-center gap-1.5 rounded-[10px] border border-rose-200/70 bg-rose-50/80 px-3 py-2 text-sm font-medium text-rose-600 transition hover:bg-rose-100"
          @click="logout"
        >
          <LogOut class="size-4" />
          退出登录
        </button>
      </section>

      <!-- 应用信息 -->
      <section
        class="rounded-[12px] border border-white/60 bg-white/55 p-5 shadow-[0_10px_30px_-24px_rgba(15,23,42,0.45)] backdrop-blur"
      >
        <div class="flex items-center gap-2">
          <Boxes class="size-4 text-blue-600" />
          <h2 class="text-sm font-semibold text-slate-900">应用信息</h2>
        </div>

        <dl class="mt-4 space-y-2.5 text-xs">
          <div class="flex items-center gap-2">
            <dt class="w-20 shrink-0 text-slate-400">名称</dt>
            <dd class="text-slate-700">OpenFlow</dd>
          </div>
          <div class="flex items-center gap-2">
            <dt class="w-20 shrink-0 text-slate-400">版本</dt>
            <dd class="font-mono text-slate-700">v{{ version }}</dd>
          </div>
          <div class="flex items-center gap-2">
            <dt class="w-20 shrink-0 text-slate-400">构建时间</dt>
            <dd class="inline-flex items-center gap-1 font-mono text-slate-700">
              <Clock3 class="size-3 text-slate-400" />
              {{ fmtTime(buildTime) }}
            </dd>
          </div>
          <div class="flex items-center gap-2">
            <dt class="w-20 shrink-0 text-slate-400">运行模式</dt>
            <dd class="font-mono text-slate-700">{{ mode }}</dd>
          </div>
          <div class="flex items-center gap-2">
            <dt class="w-20 shrink-0 text-slate-400">API 地址</dt>
            <dd class="inline-flex min-w-0 items-center gap-1">
              <span class="truncate font-mono text-slate-700">{{ apiBase }}</span>
              <button
                class="shrink-0 text-slate-400 transition hover:text-slate-600"
                title="复制"
                @click="copyText(apiBase, 'api')"
              >
                <Copy class="size-3" />
              </button>
              <span v-if="copied === 'api'" class="text-[10px] text-emerald-600">已复制</span>
            </dd>
          </div>
          <div class="flex items-center gap-2">
            <dt class="w-20 shrink-0 text-slate-400">前端地址</dt>
            <dd class="inline-flex min-w-0 items-center gap-1">
              <Globe class="size-3 shrink-0 text-slate-400" />
              <span class="truncate font-mono text-slate-700">{{ frontendOrigin }}</span>
            </dd>
          </div>
        </dl>

        <!-- 后端状态 -->
        <div class="mt-4 flex items-center gap-2 rounded-[10px] border border-white/70 bg-white/60 px-3 py-2">
          <Server class="size-3.5 text-slate-400" />
          <span class="text-xs text-slate-600">后端</span>
          <span
            :class="[
              'rounded-full px-2 py-0.5 text-[11px]',
              backendState === 'online'
                ? 'bg-emerald-50 text-emerald-600'
                : backendState === 'offline'
                  ? 'bg-rose-50 text-rose-600'
                  : 'bg-slate-100 text-slate-500',
            ]"
          >
            {{
              backendState === 'online'
                ? `在线 ${backendLatency}ms`
                : backendState === 'offline'
                  ? '不可达'
                  : '检测中…'
            }}
          </span>
          <button
            class="ml-auto inline-flex items-center gap-1 text-[11px] text-slate-500 transition hover:text-slate-700"
            @click="checkBackend"
          >
            <Activity class="size-3" />
            重新检测
          </button>
        </div>
      </section>
    </div>

    <p class="mt-4 text-[11px] text-slate-400">
      退出登录会清掉本地会话并让服务端销毁 session；手机上采集中的设备不受影响，会继续上报。
    </p>
  </div>
</template>