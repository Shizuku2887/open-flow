// 与 open-flow-server 的 FlowStatePayload 对应（snake_case）
export interface FlowState {
  device_id: string
  ts: number
  seq: number
  app: string
  active: boolean
  play_state: number
  position_ms: number
  updated_ms: number
  speed: number
  dur_sec: number
  title: string | null
  media_id: string | null
  bvid: string | null
  cid: string | null
  p: number
  page_count: number
  part_name: string | null
  confidence: string | null
  seekable: boolean
  // 服务端派生
  age_sec: number
  pos_sec: number
  stale: boolean
  server_time?: number
  // 设备匹配后由后端补上
  bound?: boolean
  user_id?: number | null
  /** 管理员标记的公用设备（电视等） */
  shared?: boolean
  /** 直播：没有 bvid/cid，只有 room_id */
  live?: boolean
  room_id?: number | null
}

export interface FlowDevices {
  server_time: number
  devices: FlowState[]
}

export interface TakeoverPending {
  id: number
  bvid: string
  room_id?: number | null
  from_device_id: string
  created_at: number
  expires_at: number
}

export interface TakeoverResult {
  /** done = 已直接暂停源端；pending = 公用设备发起，等待对方确认 */
  status: 'done' | 'pending' | string
  matched: number
  queued: string[]
  targets: string[]
  requests: TakeoverPending[]
}

export interface TakeoverRequestRow extends TakeoverPending {
  target_device_id: string
  user_id: number | null
  status: string
}

export interface DeviceInfo {
  device_id: string
  user_id: number | null
  shared: boolean
  name: string
  model: string | null
  created_at: number
  last_seen_at: number | null
}

export interface PairingCreate {
  code: string
  expires_at: number
  expires_in: number
}

export interface PairingInfo {
  code: string
  status: 'pending' | 'claimed' | 'expired' | string
  device_id: string | null
  created_at: number
  expires_at: number
  claimed_at: number | null
}