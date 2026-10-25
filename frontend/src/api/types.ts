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

export type CapabilityStatus = 'SUPPORTED' | 'UNSUPPORTED' | 'UNKNOWN'

export interface CapabilityItem {
  key: string
  label: string
  status: CapabilityStatus
  requires: string[]
  detail: string | null
}

export interface CapabilityView {
  nodeId: number
  nodeName: string
  online: boolean
  version: string | null
  probedAt: string | null
  probeError: string | null
  apiCount: number
  modules: string[] | null
  items: CapabilityItem[]
}

export interface OpsTask {
  id: number
  opType: string
  opLabel: string
  title: string
  command: string | null
  riskLevel: string
  status: string
  statusNote: string | null
  cancelRequested: boolean
  stopOnFailure: boolean
  totalCount: number
  successCount: number
  failedCount: number
  cancelledCount: number
  maxConcurrency: number
  timeoutSec: number
  userId: number | null
  username: string | null
  createdAt: string
  startedAt: string | null
  finishedAt: string | null
}

export interface OpsTaskItem {
  id: number
  nodeId: number
  nodeName: string
  seq: number
  status: string
  resultType: string | null
  resultSummary: string | null
  truncated: boolean
  errorMsg: string | null
  commandCount: number
  startedAt: string | null
  finishedAt: string | null
  durationMs: number | null
}

export interface OpsTaskDetail {
  task: OpsTask
  items: OpsTaskItem[]
  hiddenItems: number
}

export interface HealthCheckItem {
  key: string
  name: string
  result: 'PASS' | 'WARN' | 'FAIL' | 'SKIP' | 'UNKNOWN'
  durationMs: number
  detail: string | null
  reason: string | null
  suggestion: string | null
}

export interface HealthReport {
  nodeId: number
  nodeName: string
  checkedAt: string
  durationMs: number
  commandCount: number
  truncated: boolean
  overall: HealthCheckItem['result']
  summary: string
  items: HealthCheckItem[]
}

export interface TraceSession {
  id: number
  nodeId: number
  nodeName: string
  username: string | null
  uuid: string | null
  callerNumber: string | null
  destinationNumber: string | null
  startedAt: string
  until: string
  endedAt: string | null
  endReason: string | null
  active: boolean
  eventCount: number
  evicted: number
  dropped: number
  incomplete: boolean
  connected: boolean
  followed: string[]
  notes: string[]
}

export interface TraceEvent {
  seq: number
  receivedAt: string
  eventTime: string | null
  eventName: string
  uniqueId: string | null
  callUuid: string | null
  direction: string | null
  channelName: string | null
  callerNumber: string | null
  destinationNumber: string | null
  answerState: string | null
  hangupCause: string | null
  otherLegUuid: string | null
  headers: Record<string, string>
  headersTruncated: boolean
}

export interface SipTraceSession {
  id: number
  nodeId: number
  nodeName: string
  profile: string
  mode: 'MANAGED' | 'CAPTURE_ONLY'
  status: 'ACTIVE' | 'ENDED' | 'FAILED'
  active: boolean
  live: boolean
  turnedOn: boolean
  offStatus: 'NOT_OWNER' | 'PENDING' | 'DONE' | 'FAILED' | 'ABANDONED' | null
  offAttempts: number
  offError: string | null
  offAt: string | null
  userId: number | null
  username: string | null
  startedAt: string
  leaseUntil: string
  maxUntil: string
  endedAt: string | null
  endReason: string | null
  stoppedBy: string | null
  capturedCount: number
  droppedCount: number
  incomplete: boolean
  captureConnected: boolean
  notes: string[]
}

export interface SipMessage {
  seq: number
  receivedAt: string
  send: boolean
  transport: string
  remoteAddress: string
  remotePort: number
  bytes: number
  logTime: string
  request: boolean
  method: string | null
  statusCode: number | null
  reason: string | null
  requestUri: string | null
  callId: string | null
  cseq: string | null
  from: string | null
  to: string | null
  via: string | null
  contact: string | null
  userAgent: string | null
  profile: string | null
  profileSource: 'ENDPOINT' | 'CALL_ID' | 'ONLY_TRACED' | null
  text: string
  incomplete: boolean
  truncated: boolean
}

export interface SipMessagePage {
  session: SipTraceSession
  messages: SipMessage[]
  nextSeq: number
  evictedBefore: boolean
}

export interface SipCallSummary {
  callId: string
  method: string | null
  messages: number
  firstAt: string
  lastAt: string
  lastStatus: number | null
  from: string | null
  to: string | null
  incomplete: boolean
}

export interface SipTraceProfileStatus {
  name: string
  running: boolean
  managedSessions: number
  captureSessions: number
  platformOn: boolean
  offPending: boolean
}

export interface SipTraceNodeStatus {
  nodeId: number
  nodeName: string
  online: boolean
  coreLogLevel: string | null
  coreLogLevelNum: number | null
  coreLevelOk: boolean | null
  captureOpen: boolean
  captureConnected: boolean
  bufferedMessages: number
  activeNodes: number
  maxNodes: number
  activeOnNode: number
  maxSessionsPerNode: number
  profiles: SipTraceProfileStatus[]
  notes: string[]
}

export type AlarmSeverity = 'INFO' | 'WARNING' | 'CRITICAL'

export interface AlarmRecord {
  id: number
  ruleId: number
  ruleName: string
  alarmType: string
  typeLabel: string
  severity: AlarmSeverity
  nodeId: number
  nodeName: string
  objectKey: string
  status: 'FIRING' | 'RESOLVED'
  message: string | null
  triggerValue: string | null
  lastValue: string | null
  occurrence: number
  pendingSince: string | null
  firedAt: string
  lastSeenAt: string
  resolvedAt: string | null
  resolveReason: string | null
  durationSec: number | null
  acked: boolean
  ackedBy: string | null
  ackedAt: string | null
  ackComment: string | null
  inMaintenance: boolean
}

export interface AlarmSummary {
  firing: number
  unacked: number
  bySeverity: Record<AlarmSeverity, number>
  latest: AlarmRecord[]
  maintenanceNodes: number
  engine: { lastEvalAt: string | null; lastEvalMs: number; lastError: string | null; tracked: number }
}

export interface AlarmRule {
  id: number
  name: string
  alarmType: string
  typeLabel: string
  objectKind: string
  severity: AlarmSeverity
  enabled: boolean
  builtin: boolean
  scopeType: 'ALL' | 'GROUP' | 'NODE'
  scopeId: number | null
  scopeLabel: string
  thresholdValue: number | null
  thresholdMode: string
  recoveryValue: number | null
  durationSec: number
  recoverySec: number
  cooldownMin: number
  objects: string[]
  description: string | null
  createdByName: string | null
  createdAt: string
  updatedByName: string | null
  updatedAt: string
}

export interface AlarmRuleType {
  type: string
  label: string
  objectKind: string
  numeric: boolean
  modes: string[]
  defaultThreshold: number | null
  defaultRecovery: number | null
  defaultDurationSec: number
  objectFilterable: boolean
  description: string
}

export interface MaintenanceWindow {
  id: number
  nodeId: number
  nodeName: string
  reason: string
  startsAt: string
  endsAt: string
  endedEarlyAt: string | null
  createdBy: string | null
  createdAt: string
  active: boolean
}
