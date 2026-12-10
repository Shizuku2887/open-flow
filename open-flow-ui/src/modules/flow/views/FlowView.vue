<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { Clipboard, ExternalLink, PauseCircle, RefreshCw, ShieldQuestion } from 'lucide-vue-next'
import {
  approveTakeover,
  fetchDevices,
  fetchTakeovers,
  rejectTakeover,
  takeover,
} from '../api/flow'
import type { FlowState, TakeoverRequestRow } from '../types/flow'

const devices = ref<FlowState[]>([])
const requests = ref<TakeoverRequestRow[]>([])
const loading = ref(false)
const error = ref('')
const message = ref('')
const auto = ref(true)
const now = ref(Date.now())
const busyDevice = ref('')
const fromDevice = ref('')

let timer: ReturnType<typeof setInterval> | undefined

const isEmpty = computed(() => !loading.value && visibleDevices.value.length === 0)
const sharedDevices = computed(() => devices.value.filter((d) => d.shared))
// 既没在播、也没有内容信息的设备不画大卡片，单独列在「其他在线设备」
const visibleDevices = computed(() =>
  devices.value.filter((d) => d.active || d.live || !!d.title || !!d.bvid),
)
const idleDevices = computed(() =>
  devices.value.filter((d) => !(d.active || d.live || !!d.title || !!d.bvid)),
)

async function load() {
  if (loading.value) return
  loading.value = true
  try {
    const data = await fetchDevices()
    devices.value = data.devices
    error.value = ''
  } catch (e) {
    error.value = e instanceof Error ? e.message : '加载失败'
  } finally {
    loading.value = false
  }
}

async function loadRequests() {
  try {
    requests.value = await fetchTakeovers('pending')
  } catch {
    /* 待确认列表失败不打断主视图 */
  }
}

function posNow(d: FlowState): number {
  const rate = d.play_state === 3 ? d.speed || 1 : 0
  const live = d.position_ms / 1000 + (now.value / 1000 - d.ts) * rate
  const cap = d.dur_sec > 0 ? d.dur_sec : Number.MAX_SAFE_INTEGER
  return Math.max(0, Math.min(live, cap))
}

function percent(d: FlowState): number {
  if (!d.dur_sec || d.dur_sec <= 0) return 0
  return Math.max(0, Math.min(100, (posNow(d) / d.dur_sec) * 100))
}

function fmt(sec: number): string {
  const s = Math.max(0, Math.floor(sec))
  const h = Math.floor(s / 3600)
  const m = Math.floor((s % 3600) / 60)
  const r = s % 60
  const pad = (n: number) => (n < 10 ? '0' + n : '' + n)
  return h > 0 ? `${h}:${pad(m)}:${pad(r)}` : `${m}:${pad(r)}`
}

function ageText(d: FlowState): string {
  const age = Math.max(0, Math.floor(now.value / 1000 - d.ts))
  return age <= 1 ? '刚刚' : `${age}s 前`
}

function stateText(d: FlowState): string {
  if (d.play_state === 3) return `播放中 ×${d.speed || 1}`
  if (d.play_state === 2) return '已暂停'
  if (d.play_state === 6) return '缓冲中'
  return '未在播放'
}

function isLive(d: FlowState): boolean {
  return !!d.live
}

function canOpen(d: FlowState): boolean {
  return !!d.bvid || (!!d.live && !!d.room_id)
}

function targetUrl(d: FlowState): string {
  if (isLive(d)) return `https://live.bilibili.com/${d.room_id}`
  const t = Math.floor(posNow(d))
  return `https://www.bilibili.com/video/${d.bvid}?p=${d.p || 1}&t=${t}`
}

async function copyText(text: string) {
  try {
    await navigator.clipboard.writeText(text)
    message.value = '链接已复制'
  } catch {
    message.value = '浏览器不允许写剪贴板，请手动复制地址栏'
  }
}

function copyLink(d: FlowState) {
  if (!canOpen(d)) return
  copyText(targetUrl(d))
}

function openWeb(d: FlowState) {
  if (!canOpen(d)) return
  window.open(targetUrl(d), '_blank', 'noopener')
}

/** 直播房间号没反查到：让用户手输，再打开 + 声明接管 */
function askRoom(d: FlowState) {
  const raw = window.prompt('没能从播放信息里反查到房间号。\n请输入直播间房间号（例如 27015352）：')
  if (!raw) return
  const room = Number(raw.replace(/\D/g, ''))
  if (!room) {
    message.value = '房间号不合法'
    return
  }
  window.open(`https://live.bilibili.com/${room}`, '_blank', 'noopener')
  takeover({
    roomId: room,
    targetDeviceId: d.device_id,
    fromDeviceId: fromDevice.value || undefined,
  })
    .then(async (res) => {
      message.value =
        res.status === 'pending'
          ? `已按房间 ${room} 发出接管请求，等待对方确认`
          : `已按房间 ${room} 接管`
      await load()
    })
    .catch((e) => {
      message.value = e instanceof Error ? e.message : '接管失败'
    })
}

async function pauseSource(d: FlowState) {
  if (!canOpen(d) || busyDevice.value) return
  busyDevice.value = d.device_id
  message.value = ''
  try {
    const res = await takeover({
      bvid: d.bvid,
      roomId: isLive(d) ? d.room_id : undefined,
      targetDeviceId: d.device_id,
      fromDeviceId: fromDevice.value || undefined,
    })
    if (res.status === 'pending') {
      message.value = res.requests.length
        ? `已发出接管请求，等待 ${d.device_id} 的主人确认（60 秒内有效）`
        : '已发出接管请求，等待对方确认'
    } else {
      message.value =
        res.matched > 0
          ? `已通知 ${res.targets.join(', ')} 暂停播放`
          : '源端可能已经退出，未匹配到在放的设备'
    }
    await Promise.all([load(), loadRequests()])
  } catch (e) {
    message.value = e instanceof Error ? e.message : '接管声明失败'
  } finally {
    busyDevice.value = ''
  }
}

async function decide(id: number, approve: boolean) {
  try {
    if (approve) await approveTakeover(id)
    else await rejectTakeover(id)
    message.value = approve ? '已同意，对方接管生效' : '已拒绝该请求'
    await loadRequests()
  } catch (e) {
    message.value = e instanceof Error ? e.message : '处理失败'
  }
}

function secondsLeft(ms: number): number {
  return Math.max(0, Math.ceil((ms - now.value) / 1000))
}

onMounted(async () => {
  await Promise.all([load(), loadRequests()])
  timer = setInterval(() => {
    now.value = Date.now()
    if (auto.value) {
      load()
      loadRequests()
    }
  }, 2000)
})

onUnmounted(() => {
  if (timer) clearInterval(timer)
})
</script>

<template>
  <div class="flex min-h-0 flex-col">
    <!-- 头部 -->
    <div class="flex flex-wrap items-end justify-between gap-3">
      <div>
        <h1 class="text-lg font-semibold text-slate-900">接续播放</h1>
        <p class="mt-1 text-sm text-slate-500">
          手机正在放的 B 站视频与进度。点「继续播放」从当前进度接着看，「让源端暂停」会让手机停下。
        </p>
      </div>

      <div class="flex items-center gap-3">
        <label v-if="sharedDevices.length" class="flex items-center gap-2 text-xs text-slate-500">
          发起方
          <select
            v-model="fromDevice"
            class="rounded-[8px] border border-white/70 bg-white/70 px-2 py-1 text-xs text-slate-700"
          >
            <option value="">后台（直接暂停）</option>
            <option v-for="d in sharedDevices" :key="d.device_id" :value="d.device_id">
              公用设备 {{ d.device_id }}
            </option>
          </select>
        </label>
        <label class="flex cursor-pointer items-center gap-2 text-xs text-slate-500">
          <input v-model="auto" type="checkbox" class="size-3.5 accent-blue-600" />
          自动刷新
        </label>
        <button
          class="inline-flex items-center gap-1.5 rounded-[10px] border border-white/60 bg-white/60 px-3 py-2 text-xs font-medium text-slate-700 shadow-[0_1px_2px_rgba(15,23,42,0.06)] backdrop-blur transition hover:bg-white/80"
          @click="load(); loadRequests()"
        >
          <RefreshCw :class="['size-3.5', loading ? 'animate-spin' : '']" />
          刷新
        </button>
      </div>
    </div>

    <!-- 提示条 -->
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

    <!-- 待我确认 -->
    <section
      v-if="requests.length"
      class="mt-4 rounded-[12px] border border-amber-200/70 bg-amber-50/60 p-4 backdrop-blur"
    >
      <div class="flex items-center gap-2">
        <ShieldQuestion class="size-4 text-amber-600" />
        <h2 class="text-sm font-semibold text-slate-900">公用设备请求接续</h2>
        <span class="ml-auto text-[11px] text-amber-700">{{ requests.length }} 条待确认</span>
      </div>
      <ul class="mt-3 space-y-2">
        <li
          v-for="r in requests"
          :key="r.id"
          class="flex flex-wrap items-center gap-2 rounded-[10px] border border-white/70 bg-white/70 px-3 py-2"
        >
          <span class="font-mono text-xs text-slate-700">{{ r.from_device_id }}</span>
          <span class="text-xs text-slate-500">想接续</span>
          <span class="font-mono text-xs text-slate-700">{{ r.bvid || '(未知内容)' }}</span>
          <span class="ml-auto text-[11px] text-slate-400">{{ secondsLeft(r.expires_at) }}s</span>
          <button
            class="rounded-[8px] bg-emerald-600 px-3 py-1 text-[11px] font-medium text-white transition hover:bg-emerald-500"
            @click="decide(r.id, true)"
          >
            允许
          </button>
          <button
            class="rounded-[8px] border border-white/70 bg-white/80 px-3 py-1 text-[11px] text-slate-600 transition hover:bg-white"
            @click="decide(r.id, false)"
          >
            拒绝
          </button>
        </li>
      </ul>
    </section>

    <!-- 空态 -->
    <div
      v-if="isEmpty && idleDevices.length === 0"
      class="mt-6 rounded-[12px] border border-white/60 bg-white/45 px-6 py-12 text-center backdrop-blur"
    >
      <p class="text-sm font-medium text-slate-700">没有设备在播放</p>
      <p class="mt-2 text-xs text-slate-500">
        在手机上打开 OpenFlow → 设置里填后端地址并注册设备 → 开始采集，再放一个 B 站视频。
      </p>
    </div>

    <!-- 卡片 -->
    <div v-else class="mt-6 grid gap-4 md:grid-cols-2 xl:grid-cols-3">
      <article
        v-for="d in visibleDevices"
        :key="d.device_id"
        class="group flex flex-col rounded-[12px] border border-white/60 bg-white/55 p-4 shadow-[0_10px_30px_-24px_rgba(15,23,42,0.45)] backdrop-blur transition hover:bg-white/70"
      >
        <div class="flex items-start justify-between gap-2">
          <div class="min-w-0">
            <h2 class="truncate text-sm font-semibold text-slate-900" :title="d.title || '(无标题)'">
              {{ d.title || '(无标题)' }}
            </h2>
            <p v-if="d.part_name && d.part_name !== d.title" class="mt-0.5 truncate text-xs text-slate-500">
              {{ d.part_name }}
            </p>
          </div>
          <span
            :class="[
              'shrink-0 rounded-full px-2 py-0.5 text-[11px] font-medium',
              isLive(d)
                ? 'bg-sky-50 text-sky-600'
                : d.play_state === 3
                  ? 'bg-emerald-50 text-emerald-600'
                  : 'bg-slate-100 text-slate-500',
            ]"
          >
            {{ isLive(d) ? (d.play_state === 3 ? '直播中' : '直播 · 未播放') : stateText(d) }}
          </span>
        </div>

        <!-- 进度（直播没有进度） -->
        <div class="mt-3">
          <template v-if="isLive(d)">
            <div class="flex items-baseline justify-between text-xs text-slate-500">
              <span class="font-mono text-[13px] text-sky-600">
                {{ d.room_id ? 'LIVE · 房间 ' + d.room_id : 'LIVE · 房间未定位' }}
              </span>
              <span class="text-[11px] text-slate-400">直播无进度</span>
            </div>
          </template>
          <template v-else>
            <div class="flex items-baseline justify-between text-xs text-slate-500">
              <span class="font-mono text-[13px] text-slate-800">
                {{ fmt(posNow(d)) }} / {{ d.dur_sec ? fmt(d.dur_sec) : '--:--' }}
              </span>
              <span class="font-mono">P{{ d.p || 1 }}/{{ d.page_count || 1 }}</span>
            </div>
            <div class="mt-1.5 h-1.5 w-full overflow-hidden rounded-full bg-slate-200/70">
              <div
                class="h-full rounded-full bg-gradient-to-r from-sky-400 to-blue-500 transition-[width] duration-500"
                :style="{ width: percent(d) + '%' }"
              />
            </div>
          </template>
        </div>

        <!-- 元信息 -->
        <div class="mt-3 space-y-1 text-[11px] text-slate-500">
          <p class="truncate font-mono">
            {{ d.device_id }} · {{ isLive(d) ? (d.room_id ? '直播间 ' + d.room_id : '直播间未定位') : (d.bvid || '未解析 BV') }}
            <span v-if="d.seekable" class="text-emerald-600"> · 可 seek</span>
            <span v-if="d.shared" class="text-sky-600"> · 公用设备</span>
          </p>
          <p class="truncate font-mono">
            定位 {{ d.confidence || '-' }} · {{ ageText(d) }}
            <span v-if="d.stale" class="text-amber-600"> · 可能过期</span>
            <span v-if="d.bound" class="text-emerald-600"> · 已绑定</span>
          </p>
        </div>

        <!-- 操作 -->
        <div class="mt-4 flex items-center gap-2">
          <button
            class="inline-flex flex-1 items-center justify-center gap-1.5 rounded-[10px] bg-blue-600 px-3 py-2 text-xs font-medium text-white shadow-[0_6px_16px_-10px_rgba(37,99,235,0.9)] transition hover:bg-blue-500 disabled:cursor-not-allowed disabled:opacity-40"
            :disabled="!canOpen(d) && !(isLive(d) && !d.room_id)"
            @click="isLive(d) && !d.room_id ? askRoom(d) : openWeb(d)"
          >
            <ExternalLink class="size-3.5" />
            {{ isLive(d) ? (d.room_id ? '进入直播间' : '输入房间号') : '继续播放' }}
          </button>

          <button
            class="inline-flex items-center justify-center rounded-[10px] border border-white/70 bg-white/70 p-2 text-slate-500 transition hover:bg-white hover:text-slate-700 disabled:cursor-not-allowed disabled:opacity-40"
            :disabled="!canOpen(d)"
            title="复制链接"
            @click="copyLink(d)"
          >
            <Clipboard class="size-3.5" />
          </button>
        </div>
      </article>
    </div>

    <!-- 在线但没在播 -->
    <section
      v-if="idleDevices.length"
      class="mt-4 rounded-[12px] border border-white/60 bg-white/55 p-5 backdrop-blur"
    >
      <h2 class="text-sm font-semibold text-slate-900">其他在线设备</h2>
      <p class="mt-1 text-xs text-slate-500">这些设备在线上，但没有检测到播放内容（B 站没放，或拿不到会话）。</p>
      <ul class="mt-3 space-y-2">
        <li
          v-for="d in idleDevices"
          :key="d.device_id"
          class="flex items-center gap-2 rounded-[10px] border border-white/70 bg-white/60 px-3 py-2"
        >
          <span class="truncate font-mono text-xs text-slate-800">{{ d.device_id }}</span>
          <span class="ml-auto shrink-0 text-[11px] text-slate-400">{{ ageText(d) }}</span>
          <span class="shrink-0 rounded-full bg-slate-100 px-2 py-0.5 text-[11px] text-slate-500">未在播放</span>
        </li>
      </ul>
    </section>

    <p class="mt-6 text-[11px] text-slate-400">
      视频「继续播放」打开网页版带 <code>?t=</code> 的链接（精确到秒请用手机 App 的「接续」页）；
      直播只能打开直播间，没有进度可迁移。发起方选「公用设备」时，接管要等播放方在手机上确认。
    </p>
  </div>
</template>