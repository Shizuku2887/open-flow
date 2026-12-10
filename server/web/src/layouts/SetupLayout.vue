<script setup lang="ts">
import LoginFooterView from '@/modules/auth/views/LoginFooterView.vue'
import SetupView from '@/modules/setup/views/SetupView.vue'
</script>

<template>
  <div class="flex min-h-screen flex-col bg-white text-slate-900 antialiased">
    <!-- 初始化引导：项目管理员还没配置密码时才进来 -->
    <main class="flex min-h-0 flex-1 flex-col">
      <SetupView />
    </main>

    <footer class="shrink-0 border-t border-slate-100 px-5 py-2 sm:px-8">
      <LoginFooterView />
    </footer>
  </div>
</template>
