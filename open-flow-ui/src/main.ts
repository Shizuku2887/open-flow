import './assets/main.css'

import { createApp } from 'vue'
import { createPinia } from 'pinia'

import App from './App.vue'
import router from './router'
import { installSetupConflictInterceptor } from './api/interceptors'
import { useSetupStore } from './stores/setup'

const app = createApp(App)

const pinia = createPinia()
app.use(pinia)
app.use(router)

// 后端说「初始化状态变了」时，把用户送回引导页/登录页
installSetupConflictInterceptor({ router, setup: useSetupStore(pinia) })

app.mount('#app')
