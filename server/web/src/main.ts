import './assets/main.css'

import { createApp } from 'vue'
import { createPinia } from 'pinia'

import App from './App.vue'
import router from './router'
import { installSetupConflictInterceptor } from './api/interceptors'
import { useSetupStore } from './modules/setup/stores/setup'

const app = createApp(App)

const pinia = createPinia()
app.use(pinia)
app.use(router)

installSetupConflictInterceptor({ router, setup: useSetupStore(pinia) })

app.mount('#app')
