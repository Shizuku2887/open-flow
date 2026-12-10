<script setup lang="ts">
// 实时连接的小圆点：绿=推送已连上，黄=正在连/重连（此时页面退化成 8 秒慢轮询）
import { computed } from 'vue'
import { useLiveStore } from '../stores/live'

const live = useLiveStore()

const dotClass = computed(() =>
  live.status === 'live'
    ? 'bg-emerald-500'
    : live.status === 'reconnecting'
      ? 'bg-amber-400'
      : 'bg-slate-300',
)

const text = computed(() =>
  live.status === 'live' ? '实时' : live.status === 'reconnecting' ? '重连中' : '连接中',
)

const hint = computed(() =>
  live.status === 'live'
    ? '数据变化会立刻推过来，不需要定时刷新'
    : '推送没连上，页面暂时每 8 秒拉一次；连上后会自动切回实时',
)
</script>

<template>
  <span class="inline-flex items-center gap-1.5 text-[11px] text-slate-500" :title="hint">
    <span class="relative flex size-2">
      <span
        v-if="live.status === 'live'"
        class="absolute inline-flex size-2 animate-ping rounded-full bg-emerald-400/70"
      ></span>
      <span class="relative inline-flex size-2 rounded-full" :class="dotClass"></span>
    </span>
    {{ text }}
  </span>
</template>