<script setup lang="ts">

</script>

<template>
  <div class="flex min-h-screen flex-col bg-white text-slate-900 antialiased">
    <main class="flex min-h-0 flex-1">
      <nav class="flex flex-col gap-2 bg-amber-300 max-w-[10%] py-4">
        <a href="https://github.com/Shizuku2887/open-flow">
          <img src="../assets/logo_with_text.png" alt="">
        </a>

        <div class="flex flex-col px-3 bg-red-500 flex-1">
          <RouterLink to="/">首页</RouterLink>
          <RouterLink to="/about">设备匹配</RouterLink>
          <RouterLink to="/about">设备管理</RouterLink>
          <RouterLink to="/about">用户管理</RouterLink>
          <RouterLink to="/" class="mt-auto">设置</RouterLink>
        </div>
      </nav>
      <RouterView />
    </main>
  </div>
</template>