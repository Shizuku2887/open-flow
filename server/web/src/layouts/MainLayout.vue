<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink, RouterView } from 'vue-router'
import { Home, Radar, MonitorSmartphone, Users, Settings } from 'lucide-vue-next'
import { useAuthStore } from '@/modules/auth/stores/auth'

const auth = useAuthStore()

const baseNavItems = [
  { label: '首页', to: '/', icon: Home },
  { label: '设备匹配', to: '/devices/match', icon: Radar },
  { label: '设备管理', to: '/devices', icon: MonitorSmartphone },
]

// 用户管理只有管理员可见
const navItems = computed(() => {
  const items = [...baseNavItems]
  if (auth.isAdmin) {
    items.push({ label: '用户管理', to: '/users', icon: Users })
  }
  return items
})

const linkClass = (active: boolean) =>
  [
    'group relative flex items-center gap-3 rounded-[10px] px-3 py-2.5 text-sm transition-all duration-300 outline-none focus-visible:ring-2 focus-visible:ring-blue-500/30',
    active
      ? 'bg-white/70 font-medium text-slate-900 shadow-[0_1px_2px_rgba(15,23,42,0.06)]'
      : 'text-slate-500 hover:bg-white/40 hover:text-slate-900',
  ].join(' ')

const iconClass = (active: boolean) =>
  [
    'size-[18px] shrink-0 transition-colors duration-300',
    active ? 'text-blue-600' : 'text-slate-400 group-hover:text-slate-600',
  ].join(' ')

</script>

<template>
  <div class="relative flex min-h-screen bg-[linear-gradient(90deg,#eaf1fa_0%,#f2f6fb_20%,#f7f9fc_42%,#f5f7fb_100%)] text-slate-900 antialiased">
    <main class="relative flex min-h-screen w-full">
      <!-- 侧边栏：液态玻璃面板 -->
      <aside
        class="sticky top-3 my-3 ml-3 flex h-[calc(100vh-1.5rem)] w-60 shrink-0 flex-col overflow-hidden rounded-[10px] border border-white/55 bg-white/30 shadow-[0_18px_50px_-28px_rgba(15,23,42,0.35)] backdrop-blur-2xl backdrop-saturate-150">
        <!-- 折射：斜向镜面高光 + 顶部亮边 -->
        <div
          class="pointer-events-none absolute inset-0 rounded-[inherit] bg-[linear-gradient(135deg,rgba(255,255,255,0.5)_0%,rgba(255,255,255,0.08)_30%,rgba(255,255,255,0)_55%,rgba(255,255,255,0.16)_100%)]">
        </div>
        <div class="pointer-events-none absolute inset-x-8 top-0 h-px bg-white/90"></div>

        <div class="relative flex h-full flex-col px-4 py-5">
          <!-- 品牌 -->
          <a href="https://github.com/Shizuku2887/open-flow" target="_blank" rel="noreferrer"
            class="flex items-center rounded-2xl px-2 py-1.5 transition-colors duration-300 outline-none hover:bg-white/40 focus-visible:ring-2 focus-visible:ring-blue-500/30">
            <img src="@/assets/logo_with_text.png" alt="OpenFlow" class="h-auto w-40 select-none" />
          </a>

          <div class="my-4 h-px bg-white/60"></div>

          <nav class="flex flex-1 flex-col gap-1.5">
            <RouterLink v-for="item in navItems" :key="item.label" v-slot="{ href, navigate, isExactActive }"
              :to="item.to" custom>
              <a :href="href" :aria-current="isExactActive ? 'page' : undefined"
                :class="linkClass(isExactActive)" @click="navigate">
                <span
                  class="absolute top-1/2 left-0 h-5 w-[3px] -translate-y-1/2 rounded-full from-sky-400 to-blue-500 transition-opacity duration-300"
                  :class="isExactActive ? 'opacity-100' : 'opacity-0'"></span>
                <component :is="item.icon" :class="iconClass(isExactActive)" />
                <span>{{ item.label }}</span>
              </a>
            </RouterLink>

            <!-- 设置：吸附底部 -->
            <div class="mt-auto pt-4">
              <RouterLink v-slot="{ href, navigate, isExactActive }" to="/settings" custom>
                <a :href="href" :aria-current="isExactActive ? 'page' : undefined" :class="linkClass(isExactActive)"
                  @click="navigate">
                  <Settings :class="iconClass(isExactActive)" />
                  <span>设置</span>
                </a>
              </RouterLink>
            </div>
          </nav>
        </div>
      </aside>

      <!-- 内容区 -->
      <section class="min-h-0 min-w-0 flex-1 px-6 py-6">
        <RouterView />
      </section>
    </main>
  </div>
</template>