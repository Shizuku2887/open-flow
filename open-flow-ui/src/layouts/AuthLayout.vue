<script setup lang="ts">
import LoginView from '@/modules/auth/views/LoginView.vue';
</script>

<template>
  <header class="bg-amber-300 py-2 px-4">
    <div>我是Header</div>
  </header>

  <main class="bg-red-400 flex flex-1 flex-col p-4 items-center justify-center">
    <LoginView></LoginView>
  </main>

  <footer class="bg-blue-400 py-2 px-4">
    <div>我是Footer</div>
  </footer>
  
</template>