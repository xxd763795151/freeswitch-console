export type ConnState = 'DISABLED' | 'CONNECTING' | 'ONLINE' | 'RECONNECTING' | 'OFFLINE' | 'AUTH_FAILED'

export interface PageResult<T> {
  total: number
  page: number
  size: number
  records: T[]
}

export interface Me {
  id: number
  username: string
  displayName: string
  mustChangePassword: boolean
  roles: string[]
  permissions: string[]
  allNodes: boolean
  nodeIds: number[] | null
}

export interface NodeInfo {
  id: number
  name: string
  description: string | null
  host: string
  port: number
  enabled: boolean
  connectTimeoutMs: number
  commandTimeoutMs: number
  groupIds: number[]
  tags: string[]
  createdAt: string
  updatedAt: string
}

export interface StatusInfo {
  uptimeSeconds: number | null
  version: string | null
  ready: boolean | null
  sessionsSinceStartup: number | null
  sessions: number | null
  sessionsPeak: number | null
  sessionsPeak5min: number | null
  sps: number | null
  spsMax: number | null
  spsPeak: number | null
  spsPeak5min: number | null
  maxSessions: number | null
  idleCpu: number | null
}

export interface ConnectionInfo {
  nodeId: number
  state: ConnState
  eventOnline: boolean
  lastError: string | null
  lastErrorAt: string | null
  lastConnectedAt: string | null
  stateSince: string | null
  reconnectCount: number
}

export interface ProfileSummary {
  name: string
  url: string
  sipIp: string | null
  sipPort: number | null
  state: string
  inUse: number | null
  aliases: string[]
  gatewayCount: number
}

export interface LaneStats {
  nodeId: number
  queued: number
  running: number
  executed: number
  failed: number
  rejected: number
  recentErrorRate: number
  avgLatencyMs: number
  lastLatencyMs: number
}

export interface CollectView {
  consecutiveFailures: number
  lastError: string | null
  lastErrorAt: string | null
  lastSuccessAt: string | null
  lastDurationMs: number
}

export interface RuntimeSnapshot {
  nodeId: number
  connection: ConnectionInfo
  version: string | null
  status: StatusInfo | null
  statusAt: string | null
  channels: number | null
  calls: number | null
  countsAt: string | null
  profiles: ProfileSummary[] | null
  profilesAt: string | null
  gatewayTotal: number
  gatewayAbnormal: number
  gatewaysAt: string | null
  sofiaAvailable: boolean | null
  modules: string[] | null
  dataIncomplete: boolean
  lane: LaneStats
  collect: Record<string, CollectView>
  online: boolean
}

export interface NodeView {
  node: NodeInfo
  runtime: RuntimeSnapshot
}

export interface AuditEntry {
  id: number
  userId: number | null
  username: string | null
  clientIp: string | null
  opType: string
  nodeId: number | null
  nodeName: string | null
  target: string | null
  detail: string | null
  success: boolean
  resultMsg: string | null
  durationMs: number | null
  createdAt: string
}

export interface ConnLog {
  id: number
  nodeId: number
  fromState: string | null
  toState: string
  message: string | null
  createdAt: string
}

export interface NodeGroup {
  id: number
  name: string
  description: string | null
  createdAt: string
  nodeIds: number[]
}

export interface TrendPoint {
  time: number
  channels: number | null
  channelsMax: number | null
  calls: number | null
  sps: number | null
  spsMax: number | null
  maxSessions: number | null
  onlineNodes: number | null
  gatewayDown: number | null
  gatewayUp: number | null
  apiLatencyMs: number | null
  reconnects: number | null
}

export interface Trend {
  range: string
  bucketMs: number
  nodeCount: number
  points: TrendPoint[]
}

export interface NodeError {
  nodeId: number
  nodeName: string
  message: string
}

export interface ChannelRow {
  nodeId: number
  nodeName: string
  uuid: string
  direction: string | null
  state: string | null
  callState: string | null
  callerNumber: string | null
  callerName: string | null
  destination: string | null
  createdAt: string | null
  createdEpoch: number | null
  durationSeconds: number | null
  name: string
  profile: string | null
  gateway: string | null
  readCodec: string | null
  writeCodec: string | null
  callUuid: string | null
  application: string | null
  fields: Record<string, string>
}

export interface Series {
  name: string
  data: Array<[number, number | null]>
  color?: string
  area?: boolean
}
