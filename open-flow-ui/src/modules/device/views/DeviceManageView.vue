<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { MonitorSmartphone, RefreshCw, Trash2, Tv, UserRound } from 'lucide-vue-next'
import { deleteDevice, fetchDevices, updateDevice } from '@/modules/flow/api/flow'
import type { FlowState } from '@/modules/flow/types/flow'
import LiveBadge from '@/components/LiveBadge.vue'
import { useLiveStore } from '@/stores/live'

const devices = ref<FlowState[]>([])
const loading = ref(false)
const error = ref('')
const message = ref('')
const saving = ref('')
const removing = ref('')

const live = useLiveStore()
let unsubscribe: (() => void) | undefined

const sharedCount = computed(() => devices.value.filter((d) => d.shared).length)
const boundCount = computed(() => devices.value.filter((d) => d.bound).length)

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

async function toggleShared(d: FlowState) {
  if (saving.value) return
  saving.value = d.device_id
  message.value = ''
  try {
    const next = !d.shared
    await updateDevice(d.device_id, { shared: next })
    message.value = next
      ? `${d.device_id} 已标记为公用设备，它发起接管时对方需要确认`
      : `${d.device_id} 已改为个人设备，接管可直接生效`
    await load()
  } catch (e) {
    message.value = e instanceof Error ? e.message : '保存失败'
  } finally {
    saving.value = ''
  }
}

async function removeDevice(d: FlowState) {
  if (removing.value) return
  const ok = window.confirm(
    `确定删除设备 ${d.device_id} 吗？\n\n会一并清掉它的播放状态与待执行命令；手机上需要重新注册后才能再上报。`,
  )
  if (!ok) return
  removing.value = d.device_id
  message.value = ''
  try {
    await deleteDevice(d.device_id)
    message.value = `${d.device_id} 已删除`
    await load()
  } catch (e) {
    message.value = e instanceof Error ? e.message : '删除失败'
  } finally {
    removing.value = ''
  }
}

function lastSeen(ms: number | null | undefined): string {
  if (!ms) return '-'
  const diff = Math.max(0, Math.floor((Date.now() - ms) / 1000))
  if (diff < 60) return `${diff}s 前`
  if (diff < 3600) return `${Math.floor(diff / 60)}min 前`
  return `${Math.floor(diff / 3600)}h 前`
}

function ageText(d: FlowState): string {
  const age = Math.max(0, Math.floor(Date.now() / 1000 - d.ts))
  return age <= 1 ? '刚刚' : `${age}s 前`
}

onMounted(async () => {
  await load()
  unsubscribe = live.subscribe('devices', () => {
    load()
  })
})

onUnmounted(() => {
  unsubscribe?.()
  unsubscribe = undefined
})
</script>

<template>
  <div class="flex min-h-0 flex-col">
    <div class="flex flex-wrap items-end justify-between gap-3">
      <div>
        <h1 class="text-lg font-semibold text-slate-900">设备管理</h1>
        <p class="mt-1 text-sm text-slate-500">
          公用设备（电视、客厅平板等）发起接管时，播放方必须先在手机上确认；个人设备之间直接生效。
          这里只显示你自己的设备与公用设备（管理员也一样）。
        </p>
      </div>
      <div class="flex items-center gap-3 text-xs text-slate-500">
        <span>共 {{ devices.length }} 台</span>
        <span class="text-sky-600">公用 {{ sharedCount }}</span>
        <span class="text-emerald-600">已绑定 {{ boundCount }}</span>
        <LiveBadge />
        <button
          class="inline-flex items-center gap-1.5 rounded-[10px] border border-white/60 bg-white/60 px-3 py-2 text-xs font-medium text-slate-700 shadow-[0_1px_2px_rgba(15,23,42,0.06)] backdrop-blur transition hover:bg-white/80"
          @click="load"
        >
          <RefreshCw :class="['size-3.5', loading ? 'animate-spin' : '']" />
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

    <div
      v-if="devices.length === 0 && !loading"
      class="mt-6 rounded-[12px] border border-white/60 bg-white/45 px-6 py-12 text-center backdrop-blur"
    >
      <p class="text-sm font-medium text-slate-700">还没有设备</p>
      <p class="mt-2 text-xs text-slate-500">先在手机 App 里注册设备，或去「设备匹配」用匹配码绑定。</p>
    </div>

    <div v-else class="mt-6 grid gap-4 lg:grid-cols-2">
      <article
        v-for="d in devices"
        :key="d.device_id"
        class="rounded-[12px] border border-white/60 bg-white/55 p-4 shadow-[0_10px_30px_-24px_rgba(15,23,42,0.45)] backdrop-blur"
      >
        <div class="flex items-start justify-between gap-3">
          <div class="min-w-0">
            <div class="flex items-center gap-2">
              <component
                :is="d.shared ? Tv : MonitorSmartphone"
                :class="['size-4 shrink-0', d.shared ? 'text-sky-600' : 'text-slate-400']"
              />
              <span class="truncate font-mono text-sm text-slate-900">{{ d.device_id }}</span>
            </div>
            <p class="mt-1 truncate text-[11px] text-slate-500">
              最后上报 {{ ageText(d) }} · 设备活跃 {{ lastSeen(d.ts ? d.ts * 1000 : null) }}
            </p>
          </div>

          <span
            :class="[
              'shrink-0 rounded-full px-2 py-0.5 text-[11px] font-medium',
              d.shared ? 'bg-sky-50 text-sky-600' : 'bg-slate-100 text-slate-500',
            ]"
          >
            {{ d.shared ? '公用设备' : '个人设备' }}
          </span>
        </div>

        <div class="mt-3 flex items-center gap-2 text-[11px] text-slate-500">
          <UserRound class="size-3.5" />
          <span v-if="d.bound">已绑定账号 #{{ d.user_id }}</span>
          <span v-else>未绑定账号（可在「设备匹配」里绑定）</span>
        </div>

        <p v-if="d.title" class="mt-2 truncate text-xs text-slate-600" :title="d.title">
          {{ d.title }}
        </p>
        <p v-else class="mt-2 text-xs text-slate-400">当前无播放</p>

        <div class="mt-4 flex items-center justify-between gap-3 rounded-[10px] border border-white/70 bg-white/60 px-3 py-2">
          <div>
            <p class="text-xs font-medium text-slate-700">公用设备</p>
            <p class="text-[11px] text-slate-500">开启后，它接管别人的播放需要对方确认</p>
          </div>
          <div class="flex items-center gap-3">
            <button
              class="inline-flex items-center gap-1 rounded-[8px] border border-rose-200/70 bg-rose-50/80 px-2.5 py-1.5 text-[11px] font-medium text-rose-600 transition hover:bg-rose-100 disabled:opacity-40"
              :disabled="removing === d.device_id"
              @click="removeDevice(d)"
            >
              <Trash2 class="size-3.5" />
              {{ removing === d.device_id ? '删除中…' : '删除' }}
            </button>
            <button
              :class="[
                'relative h-6 w-11 rounded-full transition',
                d.shared ? 'bg-sky-500' : 'bg-slate-300',
              ]"
              :disabled="saving === d.device_id"
              @click="toggleShared(d)"
            >
              <span
                :class="[
                  'absolute top-0.5 size-5 rounded-full bg-white shadow transition-all',
                  d.shared ? 'left-[22px]' : 'left-0.5',
                ]"
              />
            </button>
          </div>
        </div>
      </article>
    </div>
  </div>
</template>