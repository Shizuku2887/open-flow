import { http } from '@/api/http'
import type { ApiResponse } from '@/api/response'
import type {
  DeviceInfo,
  FlowDevices,
  FlowState,
  PairingCreate,
  PairingInfo,
  TakeoverRequestRow,
  TakeoverResult,
} from '../types/flow'

async function unwrap<T>(p: Promise<{ data: ApiResponse<T> }>): Promise<T> {
  const { data } = await p
  if (data.code !== 200 || data.data == null) {
    throw new Error(data.message || '请求失败')
  }
  return data.data
}

/** 设备名单（后台登录态即可读，不需要设备 token） */
export function fetchDevices(): Promise<FlowDevices> {
  return unwrap<FlowDevices>(http.get('/flow/devices'))
}

/** 单台状态（点「接管」前现拉一次，避免用到 2 秒轮询的旧值） */
export function fetchDevice(deviceId: string): Promise<FlowState> {
  return unwrap<FlowState>(
    http.get('/flow/state', { params: { device_id: deviceId } }),
  )
}

/**
 * 请求接管。
 * - 视频传 bvid，直播传 roomId（二选一）
 * - 不传 fromDeviceId：以后台身份发起，直接让源端暂停
 * - 传公用设备的 fromDeviceId：后端转成待确认，等播放方同意
 */
export function takeover(opts: {
  bvid?: string | null
  roomId?: number | null
  targetDeviceId?: string
  fromDeviceId?: string
}): Promise<TakeoverResult> {
  return unwrap<TakeoverResult>(
    http.post('/flow/takeover', {
      ...(opts.bvid ? { bvid: opts.bvid } : {}),
      ...(opts.roomId ? { room_id: opts.roomId } : {}),
      ...(opts.targetDeviceId ? { target_device_id: opts.targetDeviceId } : {}),
      ...(opts.fromDeviceId ? { from_device_id: opts.fromDeviceId } : {}),
    }),
  )
}

/** 当前账号的接管请求（默认 pending） */
export async function fetchTakeovers(status = 'pending'): Promise<TakeoverRequestRow[]> {
  const data = await unwrap<{ takeovers: TakeoverRequestRow[]; server_time: number }>(
    http.get('/flow/takeovers', { params: { status } }),
  )
  return data.takeovers
}

/** 同意（会顺带暂停播放方） */
export function approveTakeover(id: number): Promise<unknown> {
  return unwrap<unknown>(http.post(`/flow/takeovers/${id}/approve`))
}

/** 拒绝 */
export function rejectTakeover(id: number): Promise<unknown> {
  return unwrap<unknown>(http.post(`/flow/takeovers/${id}/reject`))
}

/** 管理员：标记公用设备 / 改名 */
export function updateDevice(
  deviceId: string,
  patch: { shared?: boolean; name?: string; model?: string },
): Promise<DeviceInfo> {
  return unwrap<DeviceInfo>(http.patch(`/flow/devices/${encodeURIComponent(deviceId)}`, patch))
}

/** 管理员 / 所有者 / 公用设备管理者：删除设备（连带状态与命令） */
export function deleteDevice(deviceId: string): Promise<unknown> {
  return unwrap<unknown>(http.delete(`/flow/devices/${encodeURIComponent(deviceId)}`))
}

/** 生成 6 位匹配码（5 分钟有效） */
export function createPairing(): Promise<PairingCreate> {
  return unwrap<PairingCreate>(http.post('/flow/pairings'))
}

/** 当前账号最近的匹配记录（倒序） */
export async function fetchPairings(): Promise<PairingInfo[]> {
  const data = await unwrap<{ pairings: PairingInfo[]; server_time: number }>(
    http.get('/flow/pairings'),
  )
  return data.pairings
}