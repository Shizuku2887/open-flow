<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { CheckCircle2, ClipboardCopy, KeyRound, MonitorSmartphone, RefreshCw } from 'lucide-vue-next'
import { createPairing, fetchDevices, fetchPairings } from '@/modules/flow/api/flow'
import type { FlowState, PairingCreate, PairingInfo } from '@/modules/flow/types/flow'
import LiveBadge from '@/components/LiveBadge.vue'
import { useLiveStore } from '@/stores/live'

const devices = ref<FlowState[]>([])
const pairings = ref<PairingInfo[]>([])
const active = ref<PairingCreate | null>(null)
const now = ref(Date.now())
const error = ref('')
const message = ref('')
const busy = ref(false)

const live = useLiveStore()
let clock: ReturnType<typeof setInterval> | undefined
let unsubscribers: Array<() => void> = []

const boundDevices = computed(() => devices.value.filter((d) => d.bound))

const remaining = computed(() => {
  if (!active.value) return 0
  return Math.max(0, Math.ceil((active.value.expires_at - now.value) / 1000))
})

const activeStatus = computed<string>(() => {
  const current = active.value
  if (!current) return 'idle'
  const hit = pairings.value.find((p) => p.code === current.code)
  if (hit) return hit.status
  return remaining.value > 0 ? 'pending' : 'expired'
})

const matchedDeviceId = computed<string | null>(() => {
  const current = active.value
  if (!current) return null
  const hit = pairings.value.find((p) => p.code === current.code)
  return hit?.device_id ?? null
})

function errText(e: unknown): string {
  return e instanceof Error ? e.message : '请求失败'
}

function mmss(sec: number): string {
  const s = Math.max(0, Math.floor(sec))
  const m = Math.floor(s / 60)
  const r = s % 60
  return `${m}:${r < 10 ? '0' + r : r}`
}

function fmtClock(ms: number): string {
  const d = new Date(ms)
  const pad = (n: number) => (n < 10 ? '0' + n : '' + n)
  return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}

async function loadDevices() {
  try {
    const data = await fetchDevices()
    devices.value = data.devices
  } catch (e) {
    error.value = errText(e)
  }
}

async function loadPairings() {
  try {
    pairings.value = await fetchPairings()
  } catch (e) {
    error.value = errText(e)
  }
}

async function generate() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  message.value = ''
  try {
    active.value = await createPairing()
    now.value = Date.now()
    await loadPairings()
    message.value = '匹配码已生成，5 分钟内有效'
  } catch (e) {
    error.value = errText(e)
  } finally {
    busy.value = false
  }
}

async function copyCode() {
  const current = active.value
  if (!current) return
  try {
    await navigator.clipboard.writeText(current.code)
    message.value = '匹配码已复制'
  } catch {
    message.value = '浏览器不允许写剪贴板，请手动抄一下'
  }
}

function reset() {
  active.value = null
  message.value = ''
  error.value = ''
}

function statusText(status: string): string {
  if (status === 'claimed') return '已匹配'
  if (status === 'expired') return '已过期'
  if (status === 'pending') return '等待手机输入'
  return '未生成'
}

onMounted(async () => {
  await Promise.all([loadDevices(), loadPairings()])
  // 手机认领匹配码时后端会推 pairings / devices，不用再每 2 秒问一次
  unsubscribers = [
    live.subscribe('pairings', () => {
      loadPairings()
    }),
    live.subscribe('devices', () => {
      loadDevices()
    }),
  ]
  // 只用来跑倒计时，不请求后端
  clock = setInterval(() => {
    now.value = Date.now()
  }, 1000)
})

onUnmounted(() => {
  if (clock) clearInterval(clock)
  for (const unsubscribe of unsubscribers) unsubscribe()
  unsubscribers = []
})
</script>

<template>
  <div class="flex min-h-0 flex-col">
    <div class="flex flex-wrap items-end justify-between gap-3">
      <div>
        <h1 class="text-lg font-semibold text-slate-900">设备匹配</h1>
        <p class="mt-1 text-sm text-slate-500">
          用 6 位匹配码把手机绑定到当前后台账号。绑定后手机上报的播放状态会带上归属，便于多账号区分。
        </p>
      </div>
      <div class="flex items-center gap-3">
        <LiveBadge />
        <button
          class="inline-flex items-center gap-1.5 rounded-[10px] border border-white/60 bg-white/60 px-3 py-2 text-xs font-medium text-slate-700 shadow-[0_1px_2px_rgba(15,23,42,0.06)] backdrop-blur transition hover:bg-white/80"
          @click="loadDevices(); loadPairings()"
        >
          <RefreshCw class="size-3.5" />
          刷新
        </button>
      </div>
    </div>

    <div
      v-if="error"
      class="mt-4 rounded-[10px] border border-rose-200/70 bg-rose-50/80 px-3 py-2 text-sm text-rose-700"
    >
      {{ error }}
    </div>
    <div
      v-else-if="message"
      class="mt-4 rounded-[10px] border border-sky-200/70 bg-sky-50/80 px-3 py-2 text-sm text-sky-700"
    >
      {{ message }}
    </div>

    <div class="mt-6 grid gap-4 lg:grid-cols-2">
      <!-- 生成匹配码 -->
      <section
        class="rounded-[12px] border border-white/60 bg-white/55 p-5 shadow-[0_10px_30px_-24px_rgba(15,23,42,0.45)] backdrop-blur"
      >
        <div class="flex items-center gap-2">
          <KeyRound class="size-4 text-blue-600" />
          <h2 class="text-sm font-semibold text-slate-900">匹配码</h2>
          <span
            :class="[
              'ml-auto rounded-full px-2 py-0.5 text-[11px] font-medium',
              activeStatus === 'claimed'
                ? 'bg-emerald-50 text-emerald-600'
                : activeStatus === 'expired'
                  ? 'bg-rose-50 text-rose-600'
                  : activeStatus === 'pending'
                    ? 'bg-amber-50 text-amber-600'
                    : 'bg-slate-100 text-slate-500',
            ]"
          >
            {{ statusText(activeStatus) }}
          </span>
        </div>

        <div v-if="!active" class="mt-6">
          <button
            class="w-full rounded-[10px] bg-blue-600 px-4 py-3 text-sm font-medium text-white shadow-[0_8px_20px_-12px_rgba(37,99,235,0.9)] transition hover:bg-blue-500 disabled:opacity-50"
            :disabled="busy"
            @click="generate"
          >
            {{ busy ? '生成中…' : '生成匹配码' }}
          </button>
          <p class="mt-3 text-xs text-slate-500">
            换一个账号登录可分别绑定各自的手机；同一台手机重复绑定会覆盖归属。
          </p>
        </div>

        <div v-else class="mt-6">
          <div class="flex items-center justify-between gap-3">
            <div class="font-mono text-3xl font-semibold tracking-[0.35em] text-slate-900">
              {{ active.code }}
            </div>
            <button
              class="inline-flex items-center gap-1.5 rounded-[10px] border border-white/70 bg-white/70 px-3 py-2 text-xs text-slate-600 transition hover:bg-white"
              @click="copyCode"
            >
              <ClipboardCopy class="size-3.5" />
              复制
            </button>
          </div>

          <p class="mt-3 text-xs text-slate-500">
            <template v-if="activeStatus === 'claimed'">
              <span class="text-emerald-600">已匹配到设备 {{ matchedDeviceId }}</span>
            </template>
            <template v-else-if="activeStatus === 'expired'">
              已过期，请重新生成
            </template>
            <template v-else>
              剩余 <span class="font-mono">{{ mmss(remaining) }}</span>，在手机上输入这个码
            </template>
          </p>

          <div class="mt-4 flex items-center gap-2">
            <button
              class="inline-flex flex-1 items-center justify-center gap-1.5 rounded-[10px] border border-white/70 bg-white/70 px-3 py-2 text-xs font-medium text-slate-700 transition hover:bg-white"
              @click="generate"
            >
              <RefreshCw class="size-3.5" />
              换一个码
            </button>
            <button
              class="rounded-[10px] border border-white/70 bg-white/70 px-3 py-2 text-xs text-slate-500 transition hover:bg-white"
              @click="reset"
            >
              收起
            </button>
          </div>
        </div>

        <ol class="mt-6 space-y-2 text-xs text-slate-500">
          <li>1. 手机打开 OpenFlow → 设置 → 设备匹配</li>
          <li>2. 输入上面的 6 位码，点「绑定设备」</li>
          <li>3. 本页自动刷新为「已匹配」，手机随即出现在右侧列表</li>
        </ol>
      </section>

      <!-- 已匹配设备 -->
      <section
        class="rounded-[12px] border border-white/60 bg-white/55 p-5 shadow-[0_10px_30px_-24px_rgba(15,23,42,0.45)] backdrop-blur"
      >
        <div class="flex items-center gap-2">
          <MonitorSmartphone class="size-4 text-blue-600" />
          <h2 class="text-sm font-semibold text-slate-900">已匹配设备</h2>
          <span class="ml-auto text-xs text-slate-400">{{ boundDevices.length }} 台</span>
        </div>

        <p v-if="boundDevices.length === 0" class="mt-6 text-xs text-slate-500">
          还没有设备绑定。生成匹配码后在手机端输入即可。
        </p>

        <ul v-else class="mt-4 space-y-3">
          <li
            v-for="d in boundDevices"
            :key="d.device_id"
            class="rounded-[10px] border border-white/70 bg-white/60 px-3 py-2.5"
          >
            <div class="flex items-center gap-2">
              <CheckCircle2 class="size-3.5 shrink-0 text-emerald-500" />
              <span class="truncate font-mono text-xs text-slate-800">{{ d.device_id }}</span>
              <span
                v-if="d.play_state === 3"
                class="ml-auto shrink-0 rounded-full bg-emerald-50 px-2 py-0.5 text-[11px] text-emerald-600"
              >
                在播放
              </span>
              <span v-else class="ml-auto shrink-0 text-[11px] text-slate-400">{{ d.age_sec > 20 ? '离线/过期' : '空闲' }}</span>
            </div>
            <p v-if="d.title" class="mt-1 truncate text-[11px] text-slate-500" :title="d.title">
              {{ d.title }}
            </p>
            <RouterLink
              to="/"
              class="mt-1 inline-block text-[11px] text-blue-600 hover:text-blue-500"
            >
              去首页接续 →
            </RouterLink>
          </li>
        </ul>
      </section>
    </div>

    <!-- 匹配记录 -->
    <section
      class="mt-4 rounded-[12px] border border-white/60 bg-white/55 p-5 shadow-[0_10px_30px_-24px_rgba(15,23,42,0.45)] backdrop-blur"
    >
      <h2 class="text-sm font-semibold text-slate-900">最近匹配记录</h2>
      <p v-if="pairings.length === 0" class="mt-3 text-xs text-slate-500">还没有记录。</p>
      <table v-else class="mt-3 w-full text-left text-xs">
        <thead class="text-slate-400">
          <tr>
            <th class="py-1.5 font-medium">匹配码</th>
            <th class="py-1.5 font-medium">状态</th>
            <th class="py-1.5 font-medium">设备</th>
            <th class="py-1.5 font-medium">生成时间</th>
            <th class="py-1.5 font-medium">认领时间</th>
          </tr>
        </thead>
        <tbody class="text-slate-600">
          <tr v-for="p in pairings" :key="p.code + p.created_at" class="border-t border-white/60">
            <td class="py-1.5 font-mono">{{ p.code }}</td>
            <td class="py-1.5">
              <span
                :class="[
                  'rounded-full px-2 py-0.5 text-[11px]',
                  p.status === 'claimed'
                    ? 'bg-emerald-50 text-emerald-600'
                    : p.status === 'expired'
                      ? 'bg-rose-50 text-rose-600'
                      : 'bg-amber-50 text-amber-600',
                ]"
              >
                {{ statusText(p.status) }}
              </span>
            </td>
            <td class="py-1.5 font-mono">{{ p.device_id || '-' }}</td>
            <td class="py-1.5">{{ fmtClock(p.created_at) }}</td>
            <td class="py-1.5">{{ p.claimed_at ? fmtClock(p.claimed_at) : '-' }}</td>
          </tr>
        </tbody>
      </table>
    </section>
  </div>
</template>