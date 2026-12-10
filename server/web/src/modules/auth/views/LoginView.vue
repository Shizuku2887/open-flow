<script setup lang="ts">
import { ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { AlertCircle, User, Lock, Eye, EyeOff, LoaderCircle } from 'lucide-vue-next'
import { useAuthStore } from '../stores/auth'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const username = ref('')
const password = ref('')
const showPassword = ref(false)
const error = ref('')
const loading = ref(false)

// 改输入就清掉旧错误，避免一直挂着
watch([username, password], () => {
  if (error.value) error.value = ''
})

async function onSubmit() {
  if (loading.value) return
  error.value = ''
  loading.value = true
  try {
    await auth.signIn({ username: username.value, password: password.value })

    // 带着 next 进来的，登录后回到原来想去的地方
    const next = route.query.next
    await router.replace(typeof next === 'string' ? next : '/')
  } catch (e) {
    error.value = e instanceof Error ? e.message : '登录失败，请稍后再试'
  } finally {
    loading.value = false
  }
}
</script>

<template>
    <div
        class="relative isolate flex flex-1 self-stretch items-center justify-center overflow-hidden bg-white px-6 py-14">
        <!-- 背景色光：磨砂玻璃背后必须有颜色，否则只剩灰 -->
        <div class="pointer-events-none absolute inset-0 overflow-hidden">
            <div
                class="absolute top-[14%] left-[16%] size-96 rounded-full bg-sky-300/60 blur-[90px] animate-[drift_18s_ease-in-out_infinite]">
            </div>
            <div
                class="absolute top-[32%] right-[12%] size-88 rounded-full bg-blue-400/50 blur-[100px] animate-[drift_22s_ease-in-out_infinite_reverse]">
            </div>
            <div
                class="absolute bottom-[10%] left-[34%] size-104 rounded-full bg-violet-300/50 blur-[110px] animate-[drift_26s_ease-in-out_infinite]">
            </div>
            <div
                class="absolute top-1/2 left-1/2 size-72 -translate-x-1/2 -translate-y-1/2 rounded-full bg-cyan-200/50 blur-[80px]">
            </div>
        </div>

        <!-- 无卡片：品牌与表单直接浮在光上 -->
        <div class="relative flex w-full max-w-85 flex-col items-center">
            <img src="@/assets/logo_with_text.png" alt="OpenFlow" class=" w-auto select-none" />

            <form class="mt-10 flex w-full flex-col gap-4 px-8" novalidate @submit.prevent="onSubmit">
                <!-- 错误提示 -->
                <div v-if="error" role="alert" aria-live="polite"
                    class="flex items-start gap-2 rounded-2xl border border-rose-200/80 bg-rose-50/85 px-3.5 py-2.5 text-xs leading-5 text-rose-600 shadow-[0_12px_30px_-26px_rgba(225,29,72,0.8)] backdrop-blur">
                    <AlertCircle class="mt-0.5 size-3.5 shrink-0" />
                    <span>{{ error }}</span>
                </div>

                <!-- 用户名：磨砂输入框 -->
                <div class="group relative">
                    <User
                        class="pointer-events-none absolute top-1/2 left-4 z-10 size-4 -translate-y-1/2 text-slate-400 transition-colors duration-200 group-focus-within:text-blue-500" />
                    <input id="username" v-model="username" type="text" name="username" autocomplete="username"
                        aria-label="用户名" placeholder="请输入用户名" :aria-invalid="error ? 'true' : 'false'"
                        class="frost h-10 w-full rounded-2xl border select-none bg-slate-100/60 pr-4 pl-11 text-sm text-slate-800 caret-blue-600 shadow-[0_12px_30px_-24px_rgba(15,23,42,0.45)] backdrop-blur-2xl backdrop-saturate-150 transition-colors duration-200 outline-none placeholder:text-slate-400 hover:border-white/90 hover:bg-slate-100/75 focus:border-blue-500/60 focus:bg-white/85 focus:ring-4 focus:ring-blue-500/12"
                        :class="error ? 'border-rose-300/80' : 'border-white/70'" />
                </div>

                <!-- 密码 -->
                <div class="group relative">
                    <Lock
                        class="pointer-events-none absolute top-1/2 left-4 z-10 size-4 -translate-y-1/2 text-slate-400 transition-colors duration-200 group-focus-within:text-blue-500" />
                    <input id="password" v-model="password" :type="showPassword ? 'text' : 'password'" name="password"
                        autocomplete="current-password" aria-label="密码" placeholder="请输入密码"
                        :aria-invalid="error ? 'true' : 'false'"
                        class="frost h-10 w-full rounded-2xl border select-none bg-slate-100/60 pr-12 pl-11 text-sm text-slate-800 caret-blue-600 shadow-[0_12px_30px_-24px_rgba(15,23,42,0.45)] backdrop-blur-2xl backdrop-saturate-150 transition-colors duration-200 outline-none placeholder:text-slate-400 hover:border-white/90 hover:bg-slate-100/75 focus:border-blue-500/60 focus:bg-white/85 focus:ring-4 focus:ring-blue-500/12"
                        :class="error ? 'border-rose-300/80' : 'border-white/70'" />
                    <button type="button"
                        class="absolute top-1/2 right-2.5 z-10 flex size-8 -translate-y-1/2 items-center justify-center rounded-xl text-slate-400 transition-colors duration-200 hover:bg-white/70 hover:text-slate-600 group-focus-within:text-blue-500"
                        :aria-label="showPassword ? '隐藏密码' : '显示密码'" @click="showPassword = !showPassword">
                        <EyeOff v-if="showPassword" class="size-4" />
                        <Eye v-else class="size-4" />
                    </button>
                </div>

                <!-- 提交 -->
                <button type="submit" :disabled="loading"
                    class="mt-2 inline-flex h-10 w-full items-center justify-center gap-2 rounded-2xl select-none bg-blue-600 text-sm font-medium tracking-wide text-white transition-colors duration-200 outline-none hover:bg-blue-700 focus-visible:ring-4 focus-visible:ring-blue-500/25 active:bg-blue-800 disabled:cursor-not-allowed disabled:bg-blue-500/70">
                    <LoaderCircle v-if="loading" class="size-4 animate-spin" />
                    {{ loading ? '登录中…' : '登录' }}
                </button>
            </form>
        </div>
    </div>
</template>

<style scoped>
/* 磨砂颗粒：给玻璃一点细微的漫反射噪声，避免像一块半透明色块 */
.frost {
    background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='140' height='140'%3E%3Cfilter id='n'%3E%3CfeTurbulence type='fractalNoise' baseFrequency='0.85' numOctaves='3' stitchTiles='stitch'/%3E%3CfeColorMatrix type='saturate' values='0'/%3E%3C/filter%3E%3Crect width='140' height='140' filter='url(%23n)' opacity='0.055'/%3E%3C/svg%3E");
    background-size: 140px 140px;
    background-repeat: repeat;
}

@keyframes drift {

    0%,
    100% {
        transform: translate3d(0, 0, 0) scale(1);
    }

    50% {
        transform: translate3d(2.5rem, -1.5rem, 0) scale(1.08);
    }
}

@media (prefers-reduced-motion: reduce) {
    :deep(*) {
        animation: none !important;
    }
}
</style>