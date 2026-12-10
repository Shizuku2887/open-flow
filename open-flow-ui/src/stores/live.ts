import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { config } from '@/config'

/**
 * 后台页面的实时通道。
 *
 * 服务端只在「数据变了」时推一条 `{"type":"change","topic":"devices"}`，
 * 页面收到后自己去重拉那一个接口 —— 数据裁剪和权限过滤仍然只有一套逻辑。
 *
 * 断线时不会让你盯着一个不动的页面：退避重连，同时以 8 秒的慢轮询兜底，
 * 连上以后慢轮询自动停。
 */
export type LiveTopic = 'devices' | 'pairings' | 'takeovers'

const ALL_TOPICS: LiveTopic[] = ['devices', 'pairings', 'takeovers']

/** 断线兜底的慢轮询间隔 */
const FALLBACK_POLL_MS = 8000
const RETRY_MIN_MS = 1000
const RETRY_MAX_MS = 10000

type Listener = () => void

export const useLiveStore = defineStore('live', () => {
  const connected = ref(false)
  /** 从未连上过：用来区分「正在连」和「断过又重连中」 */
  const everConnected = ref(false)

  const status = computed(() =>
    connected.value ? 'live' : everConnected.value ? 'reconnecting' : 'connecting',
  )

  const listeners = new Map<LiveTopic, Set<Listener>>()
  let socket: WebSocket | null = null
  let retryTimer: number | undefined
  let retryDelay = RETRY_MIN_MS
  let fallbackTimer: number | undefined
  let stopped = false

  function endpoint(): string {
    const base = (config.apiBaseUrl || '/api').replace(/\/+$/, '')
    const target = /^https?:/i.test(base)
      ? base.replace(/^http/i, 'ws')
      : window.location.origin.replace(/^http/i, 'ws') + (base.startsWith('/') ? base : '/' + base)
    return `${target}/flow/ws`
  }

  function emit(topics: LiveTopic[]) {
    for (const topic of topics) {
      const set = listeners.get(topic)
      if (!set) continue
      for (const cb of set) cb()
    }
  }

  function startFallback() {
    if (fallbackTimer !== undefined) return
    fallbackTimer = window.setInterval(() => emit(ALL_TOPICS), FALLBACK_POLL_MS)
  }

  function stopFallback() {
    if (fallbackTimer === undefined) return
    window.clearInterval(fallbackTimer)
    fallbackTimer = undefined
  }

  function scheduleRetry() {
    window.clearTimeout(retryTimer)
    retryTimer = window.setTimeout(connect, retryDelay)
    retryDelay = Math.min(Math.round(retryDelay * 1.7), RETRY_MAX_MS)
  }

  function connect() {
    if (stopped) return
    if (socket && (socket.readyState === WebSocket.OPEN || socket.readyState === WebSocket.CONNECTING)) return

    let ws: WebSocket
    try {
      ws = new WebSocket(endpoint())
    } catch {
      startFallback()
      scheduleRetry()
      return
    }
    socket = ws

    ws.onopen = () => {
      connected.value = true
      everConnected.value = true
      retryDelay = RETRY_MIN_MS
      stopFallback()
      // 连上先整体对一次表，避免断线期间的数据缺口
      emit(ALL_TOPICS)
    }

    ws.onmessage = (event) => {
      let payload: { type?: string; topic?: string } | null = null
      try {
        payload = JSON.parse(String(event.data))
      } catch {
        return
      }
      if (!payload) return
      // hello / ping 都当作「对一次表」，顺手覆盖过期这类没有写操作的变化
      if (payload.type === 'ping' || payload.type === 'hello') {
        emit(ALL_TOPICS)
        return
      }
      if (payload.type !== 'change') return
      if (payload.topic === 'all') emit(ALL_TOPICS)
      else if (payload.topic) emit([payload.topic as LiveTopic])
    }

    ws.onerror = () => {
      // 交给 onclose 统一处理
      try {
        ws.close()
      } catch {
        /* 忽略 */
      }
    }

    ws.onclose = () => {
      if (socket === ws) socket = null
      connected.value = false
      if (stopped) return
      startFallback()
      scheduleRetry()
    }
  }

  /**
   * 订阅一类变化。第一次订阅时建立连接。
   * 返回取消订阅函数（组件 onUnmounted 里调用）。
   */
  function subscribe(topic: LiveTopic, cb: Listener): () => void {
    let set = listeners.get(topic)
    if (!set) {
      set = new Set()
      listeners.set(topic, set)
    }
    set.add(cb)
    stopped = false
    connect()
    return () => {
      set.delete(cb)
    }
  }

  /** 手动断开（登出时用得上） */
  function disconnect() {
    stopped = true
    stopFallback()
    window.clearTimeout(retryTimer)
    const ws = socket
    socket = null
    connected.value = false
    everConnected.value = false
    retryDelay = RETRY_MIN_MS
    try {
      ws?.close()
    } catch {
      /* 忽略 */
    }
  }

  return {
    connected,
    status,
    subscribe,
    disconnect,
  }
})