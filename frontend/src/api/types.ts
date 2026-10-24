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

export interface Registration {
  profile: string
  callId: string
  user: string
  contact: string
  agent: string
  status: string
  expires: string | null
  expiresInSeconds: number | null
  pingStatus: string
  networkIp: string
  networkPort: string
  sipAuthUser: string
  sipAuthRealm: string
  host: string | null
}

export interface RegistrationRow {
  nodeId: number
  nodeName: string
  registration: Registration
}

/** 注册列表中的一条记录：节点 + Profile + 用户 + Call-ID + Contact 共同确定一个终端 */
export interface SipTestTarget {
  nodeId: number
  profile: string
  user: string
  callId: string
  contact: string
}

export interface SipTestLeg {
  profile: string
  user: string
  contact: string
  callId: string
  uuid: string
  ringTimeoutSec: number | null
  answeredAt: string | null
  hangupCause: string | null
  detail: string | null
}

export type SipTestPhase = 'SUBMITTED' | 'RINGING_A' | 'ANSWERED_A' | 'PLAYING' | 'PLAYED' | 'CALLING_B' | 'RINGING_B' | 'ANSWERED_B' | 'BRIDGED'
export type SipTestResult = 'COMPLETED' | 'INTERRUPTED' | 'CANCELLED' | 'TIMEOUT' | 'FAILED' | 'UNKNOWN'

export interface SipTestTask {
  id: number
  type: 'PLAYBACK' | 'BRIDGE'
  phase: SipTestPhase
  result: SipTestResult | null
  active: boolean
  unconfirmed: boolean
  stage: 'SUBMITTED' | 'ESTABLISHED' | 'FINISHED'
  resultMsg: string | null
  userId: number | null
  username: string | null
  nodeId: number
  nodeName: string
  a: SipTestLeg
  b: SipTestLeg | null
  audio: string | null
  loops: number | null
  playedCount: number | null
  maxDurationSec: number
  callerIdName: string
  callerIdNumber: string
  jobUuid: string | null
  bridgedAt: string | null
  startedAt: string
  endedAt: string | null
  durationMs: number | null
}

export interface SipTestOptions {
  nodeId: number
  nodeName: string
  httpAudio: boolean | null
  maxLoops: number
  defaultRingTimeoutSec: number
  maxRingTimeoutSec: number
  defaultMaxDurationSec: number
  maxDurationSec: number
  callerIdName: string
  callerIdNumber: string
}

export interface Series {
  name: string
  data: Array<[number, number | null]>
  color?: string
  area?: boolean
}
