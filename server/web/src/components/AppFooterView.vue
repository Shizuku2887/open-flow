<script setup lang="ts">
// 应用底栏：登录页、引导页共用（版本号来自 vite define）
const version = __APP_VERSION__
</script>

<template>
    <div class="flex flex-col items-center justify-between gap-2 text-[11px] text-slate-400">
        <div class="flex items-center gap-5 select-none">
            <a href="https://github.com/Shizuku2887/open-flow" class="transition-colors hover:text-slate-600">Github</a>
            <span class="text-slate-300">OpenFlow · ver {{ version }}</span>
        </div>
    </div>
</template>