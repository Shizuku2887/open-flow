<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import {
  KeyRound,
  Plus,
  RefreshCw,
  ShieldCheck,
  Trash2,
  UserRound,
  UsersRound,
  X,
} from 'lucide-vue-next'
import { createUser, deleteUser, fetchGroups, fetchUsers, updateUser } from '../api/user'
import type { AdminUser, UserGroup } from '../types/user'
import { useAuthStore } from '@/modules/auth/stores/auth'

type Dialog = 'create' | 'groups' | 'password' | null

const auth = useAuthStore()
const users = ref<AdminUser[]>([])
const groups = ref<UserGroup[]>([])
const loading = ref(false)
const error = ref('')
const message = ref('')
const busy = ref(false)

const dialog = ref<Dialog>(null)
const target = ref<AdminUser | null>(null)
const form = reactive({ username: '', password: '', groups: [] as string[] })

const adminCount = computed(() => users.value.filter((u) => u.is_admin).length)

function errText(e: unknown): string {
  return e instanceof Error ? e.message : '请求失败'
}

async function load() {
  if (loading.value) return
  loading.value = true
  try {
    const [u, g] = await Promise.all([fetchUsers(), fetchGroups()])
    users.value = u
    groups.value = g
    error.value = ''
  } catch (e) {
    error.value = errText(e)
  } finally {
    loading.value = false
  }
}

function openCreate() {
  dialog.value = 'create'
  target.value = null
  form.username = ''
  form.password = ''
  form.groups = ['users']
  message.value = ''
}

function openGroups(u: AdminUser) {
  dialog.value = 'groups'
  target.value = u
  form.groups = [...(u.groups || [])]
  message.value = ''
}

function openPassword(u: AdminUser) {
  dialog.value = 'password'
  target.value = u
  form.password = ''
  message.value = ''
}

function close() {
  dialog.value = null
  target.value = null
  busy.value = false
}

function toggleGroup(name: string) {
  const idx = form.groups.indexOf(name)
  if (idx >= 0) form.groups.splice(idx, 1)
  else form.groups.push(name)
}

async function submitCreate() {
  if (busy.value) return
  busy.value = true
  try {
    await createUser({
      username: form.username.trim(),
      password: form.password,
      groups: [...form.groups],
    })
    message.value = `已创建用户 ${form.username.trim()}`
    close()
    await load()
  } catch (e) {
    message.value = errText(e)
    busy.value = false
  }
}

async function submitGroups() {
  const u = target.value
  if (!u || busy.value) return
  busy.value = true
  try {
    await updateUser(u.id, { groups: [...form.groups] })
    message.value = `${u.username} 的分组已更新`
    close()
    await load()
  } catch (e) {
    message.value = errText(e)
    busy.value = false
  }
}

async function submitPassword() {
  const u = target.value
  if (!u || busy.value) return
  busy.value = true
  try {
    await updateUser(u.id, { password: form.password })
    message.value = `${u.username} 的密码已重置，请线下告知本人`
    close()
    await load()
  } catch (e) {
    message.value = errText(e)
    busy.value = false
  }
}

async function remove(u: AdminUser) {
  if (!window.confirm(`确定删除用户 ${u.username}？\n\n它的设备会变成"未绑定"，设备本身不会被删除。`)) return
  try {
    await deleteUser(u.id)
    message.value = `已删除用户 ${u.username}`
    await load()
  } catch (e) {
    message.value = errText(e)
  }
}

function permText(list: string[]): string {
  if (!list || list.length === 0) return '无'
  return list.join('、')
}

onMounted(load)
</script>

<template>
  <div class="flex min-h-0 flex-col">
    <div class="flex flex-wrap items-end justify-between gap-3">
      <div>
        <h1 class="text-lg font-semibold text-slate-900">用户管理</h1>
        <p class="mt-1 text-sm text-slate-500">
          只有管理员（<code class="font-mono text-[12px]">restricted.read</code>）能进入。可新建用户、改分组、重置密码、删除。
        </p>
      </div>
      <div class="flex items-center gap-3 text-xs text-slate-500">
        <span>共 {{ users.length }} 个账号</span>
        <span class="text-sky-600">管理员 {{ adminCount }}</span>
        <button
          class="inline-flex items-center gap-1.5 rounded-[10px] border border-white/60 bg-white/60 px-3 py-2 text-xs font-medium text-slate-700 shadow-[0_1px_2px_rgba(15,23,42,0.06)] backdrop-blur transition hover:bg-white/80"
          @click="load"
        >
          <RefreshCw :class="['size-3.5', loading ? 'animate-spin' : '']" />
          刷新
        </button>
        <button
          class="inline-flex items-center gap-1.5 rounded-[10px] bg-blue-600 px-3 py-2 text-xs font-medium text-white shadow-[0_6px_16px_-10px_rgba(37,99,235,0.9)] transition hover:bg-blue-500"
          @click="openCreate"
        >
          <Plus class="size-3.5" />
          新建用户
        </button>
      </div>
    </div>

    <div
      v-if="error"
      class="mt-4 rounded-[10px] border border-rose-200/70 bg-rose-50/80 px-3 py-2 text-sm text-rose-700"
    >
      {{ error }}
    </div>
    <div
      v-else-if="message"
      class="mt-4 rounded-[10px] border border-sky-200/70 bg-sky-50/80 px-3 py-2 text-sm text-sky-700"
    >
      {{ message }}
    </div>

    <div
      v-if="!auth.isAdmin"
      class="mt-6 rounded-[12px] border border-white/60 bg-white/45 px-6 py-12 text-center backdrop-blur"
    >
      <p class="text-sm font-medium text-slate-700">你没有用户管理权限</p>
      <p class="mt-2 text-xs text-slate-500">需要 superusers 组（restricted.read）。</p>
    </div>

    <section
      v-else
      class="mt-6 rounded-[12px] border border-white/60 bg-white/55 p-5 shadow-[0_10px_30px_-24px_rgba(15,23,42,0.45)] backdrop-blur"
    >
      <table class="w-full text-left text-xs">
        <thead class="text-slate-400">
          <tr>
            <th class="py-2 font-medium">ID</th>
            <th class="py-2 font-medium">用户名</th>
            <th class="py-2 font-medium">分组</th>
            <th class="py-2 font-medium">权限</th>
            <th class="py-2 font-medium">设备</th>
            <th class="py-2 font-medium">角色</th>
            <th class="py-2 text-right font-medium">操作</th>
          </tr>
        </thead>
        <tbody class="text-slate-600">
          <tr v-for="u in users" :key="u.id" class="border-t border-white/60 align-middle">
            <td class="py-2 font-mono">{{ u.id }}</td>
            <td class="py-2">
              <span class="inline-flex items-center gap-1.5">
                <UserRound class="size-3.5 text-slate-400" />
                {{ u.username }}
                <span v-if="auth.user && auth.user.id === u.id" class="text-[10px] text-blue-500">（就是你）</span>
              </span>
            </td>
            <td class="py-2">
              <span
                v-for="g in u.groups"
                :key="g"
                class="mr-1 inline-block rounded-full bg-slate-100 px-2 py-0.5 text-[10px] text-slate-600"
              >
                {{ g }}
              </span>
            </td>
            <td class="py-2 font-mono text-[11px]">{{ permText(u.permissions) }}</td>
            <td class="py-2 font-mono">{{ u.device_count }}</td>
            <td class="py-2">
              <span
                v-if="u.is_admin"
                class="inline-flex items-center gap-1 rounded-full bg-sky-50 px-2 py-0.5 text-[11px] text-sky-600"
              >
                <ShieldCheck class="size-3" />
                管理员
              </span>
              <span v-else class="rounded-full bg-slate-100 px-2 py-0.5 text-[11px] text-slate-500">普通用户</span>
            </td>
            <td class="py-2">
              <div class="flex items-center justify-end gap-1.5">
                <button
                  class="inline-flex items-center gap-1 rounded-[8px] border border-white/70 bg-white/70 px-2 py-1 text-[11px] text-slate-600 transition hover:bg-white"
                  @click="openGroups(u)"
                >
                  <UsersRound class="size-3" />
                  分组
                </button>
                <button
                  class="inline-flex items-center gap-1 rounded-[8px] border border-white/70 bg-white/70 px-2 py-1 text-[11px] text-slate-600 transition hover:bg-white"
                  @click="openPassword(u)"
                >
                  <KeyRound class="size-3" />
                  密码
                </button>
                <button
                  class="inline-flex items-center gap-1 rounded-[8px] border border-rose-200/70 bg-rose-50/80 px-2 py-1 text-[11px] text-rose-600 transition hover:bg-rose-100 disabled:opacity-40"
                  :disabled="auth.user ? auth.user.id === u.id : false"
                  :title="auth.user && auth.user.id === u.id ? '不能删除当前登录账号' : ''"
                  @click="remove(u)"
                >
                  <Trash2 class="size-3" />
                  删除
                </button>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
    </section>

    <!-- 弹窗 -->
    <div
      v-if="dialog"
      class="fixed inset-0 z-50 flex items-center justify-center bg-slate-900/30 px-4 backdrop-blur-sm"
      @click.self="close"
    >
      <div class="w-full max-w-[460px] rounded-[14px] border border-white/70 bg-white/95 p-5 shadow-[0_24px_60px_-30px_rgba(15,23,42,0.6)]">
        <div class="flex items-center justify-between">
          <h2 class="text-sm font-semibold text-slate-900">
            {{ dialog === 'create' ? '新建用户' : dialog === 'groups' ? `修改分组 · ${target?.username}` : `重置密码 · ${target?.username}` }}
          </h2>
          <button class="text-slate-400 transition hover:text-slate-600" @click="close">
            <X class="size-4" />
          </button>
        </div>

        <!-- 新建 -->
        <div v-if="dialog === 'create'" class="mt-4 space-y-3">
          <label class="block text-xs text-slate-500">
            用户名
            <input
              v-model="form.username"
              class="mt-1 w-full rounded-[8px] border border-slate-200 bg-white px-3 py-2 text-sm text-slate-800 outline-none focus:border-blue-400"
              placeholder="3-32 位，字母数字 _ - ."
            />
          </label>
          <label class="block text-xs text-slate-500">
            初始密码
            <input
              v-model="form.password"
              type="password"
              class="mt-1 w-full rounded-[8px] border border-slate-200 bg-white px-3 py-2 text-sm text-slate-800 outline-none focus:border-blue-400"
              placeholder="至少 6 位"
            />
          </label>
          <div>
            <p class="text-xs text-slate-500">分组</p>
            <div class="mt-1.5 flex flex-wrap gap-2">
              <button
                v-for="g in groups"
                :key="g.name"
                :class="[
                  'rounded-full border px-3 py-1 text-[11px] transition',
                  form.groups.includes(g.name)
                    ? 'border-blue-300 bg-blue-50 text-blue-600'
                    : 'border-slate-200 bg-white text-slate-500 hover:bg-slate-50',
                ]"
                @click="toggleGroup(g.name)"
              >
                {{ g.name }}
                <span class="text-[10px] text-slate-400">({{ g.permissions.join(',') || '无' }})</span>
              </button>
            </div>
          </div>
          <button
            class="mt-2 w-full rounded-[10px] bg-blue-600 py-2 text-sm font-medium text-white transition hover:bg-blue-500 disabled:opacity-50"
            :disabled="busy || form.username.trim().length < 3 || form.password.length < 6"
            @click="submitCreate"
          >
            {{ busy ? '创建中…' : '创建' }}
          </button>
        </div>

        <!-- 改分组 -->
        <div v-else-if="dialog === 'groups'" class="mt-4 space-y-3">
          <div class="flex flex-wrap gap-2">
            <button
              v-for="g in groups"
              :key="g.name"
              :class="[
                'rounded-full border px-3 py-1 text-[11px] transition',
                form.groups.includes(g.name)
                  ? 'border-blue-300 bg-blue-50 text-blue-600'
                  : 'border-slate-200 bg-white text-slate-500 hover:bg-slate-50',
              ]"
              @click="toggleGroup(g.name)"
            >
              {{ g.name }}
              <span class="text-[10px] text-slate-400">({{ g.permissions.join(',') || '无' }})</span>
            </button>
          </div>
          <p class="text-[11px] text-slate-400">去掉 superusers 即降级为普通用户；系统会阻止把最后一个管理员降级。</p>
          <button
            class="w-full rounded-[10px] bg-blue-600 py-2 text-sm font-medium text-white transition hover:bg-blue-500 disabled:opacity-50"
            :disabled="busy"
            @click="submitGroups"
          >
            {{ busy ? '保存中…' : '保存' }}
          </button>
        </div>

        <!-- 重置密码 -->
        <div v-else class="mt-4 space-y-3">
          <label class="block text-xs text-slate-500">
            新密码
            <input
              v-model="form.password"
              type="password"
              class="mt-1 w-full rounded-[8px] border border-slate-200 bg-white px-3 py-2 text-sm text-slate-800 outline-none focus:border-blue-400"
              placeholder="至少 6 位"
            />
          </label>
          <button
            class="w-full rounded-[10px] bg-blue-600 py-2 text-sm font-medium text-white transition hover:bg-blue-500 disabled:opacity-50"
            :disabled="busy || form.password.length < 6"
            @click="submitPassword"
          >
            {{ busy ? '保存中…' : '重置密码' }}
          </button>
        </div>
      </div>
    </div>
  </div>
</template>