<script setup lang="ts">
import LoginFooterView from '@/modules/auth/views/LoginFooterView.vue';
import LoginView from '@/modules/auth/views/LoginView.vue'
</script>

<template>
  <div class="flex min-h-screen flex-col bg-white text-slate-900 antialiased">
    <!-- 主体：铺满剩余高度，背景光与玻璃卡片由 LoginView 自己负责 -->
    <main class="flex min-h-0 flex-1 flex-col">
      <LoginView />
    </main>

    <!-- 底栏：一行灰字，不抢焦点 -->
    <footer class="shrink-0 border-t border-slate-100 px-5 py-2 sm:px-8">
      <LoginFooterView />
    </footer>
  </div>
</template>