<template>
  <el-drawer :model-value="modelValue" size="62%" :title="`Channel 详情 · ${detail?.nodeName ?? ''}`"
             @update:model-value="v => emit('update:modelValue', v)" @open="onOpen" destroy-on-close>
    <div v-loading="loading" class="detail">
      <el-result v-if="error" icon="warning" :title="error" sub-title="Channel 可能已经结束">
        <template #extra><el-button @click="load">重试</el-button></template>
      </el-result>
      <template v-else-if="detail">
        <div class="toolbar">
          <span class="mono">{{ detail.uuid }}</span>
          <el-button link size="small" @click="copy(detail.uuid)">复制</el-button>
          <div class="spacer" />
          <el-button size="small" icon="Refresh" @click="load">刷新</el-button>
        </div>
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="状态">{{ detail.state }}</el-descriptions-item>
          <el-descriptions-item label="呼叫状态">{{ detail.callState }}</el-descriptions-item>
          <el-descriptions-item label="方向">{{ detail.direction }}</el-descriptions-item>
          <el-descriptions-item label="Codec">{{ detail.readCodec }} / {{ detail.writeCodec }}</el-descriptions-item>
          <el-descriptions-item label="主叫">{{ detail.callerNumber }} {{ detail.callerName }}</el-descriptions-item>
          <el-descriptions-item label="被叫">{{ detail.destination }}</el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ fmtTime(detail.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="应答时间">{{ fmtTime(detail.answeredAt) }}</el-descriptions-item>
          <el-descriptions-item label="对端 Leg">
            <el-link v-if="detail.otherLegUuid" type="primary" class="mono" @click="jump(detail.otherLegUuid)">{{ detail.otherLegUuid }}</el-link>
            <span v-else>-</span>
          </el-descriptions-item>
          <el-descriptions-item label="Bridge UUID">
            <el-link v-if="detail.bridgeUuid" type="primary" class="mono" @click="jump(detail.bridgeUuid)">{{ detail.bridgeUuid }}</el-link>
            <span v-else>-</span>
          </el-descriptions-item>
        </el-descriptions>

        <div class="actions toolbar">
          <el-button v-perm="'call:hangup'" type="danger" size="small" @click="hangupVisible = true">挂断</el-button>
          <el-button v-perm="'call:transfer'" size="small" @click="transferVisible = true">转接</el-button>
          <template v-if="auth.has('call:control')">
            <el-button size="small" @click="act('hold', { hold: true })">保持</el-button>
            <el-button size="small" @click="act('hold', { hold: false })">恢复</el-button>
            <el-button size="small" @click="recordVisible = true">录音</el-button>
          </template>
          <el-button v-perm="'call:setvar'" size="small" @click="setvarVisible = true">修改变量</el-button>
          <div class="spacer" />
          <el-button v-if="auth.has('trace:control')" size="small" icon="Aim" @click="goTool('/calls/trace')">追踪事件</el-button>
          <el-button v-if="auth.has('diagnose:run')" size="small" icon="FirstAidKit" @click="goTool('/tools/call')">通话诊断</el-button>
        </div>

        <el-tabs v-model="tab">
          <el-tab-pane label="基本信息" name="basic"><KvTable :data="detail.basic" /></el-tab-pane>
          <el-tab-pane label="SIP 变量" name="sip"><KvTable :data="detail.sip" /></el-tab-pane>
          <el-tab-pane label="RTP" name="rtp"><KvTable :data="detail.rtp" /></el-tab-pane>
          <el-tab-pane label="Codec" name="codec"><KvTable :data="detail.codec" /></el-tab-pane>
          <el-tab-pane label="关联 Leg" name="legs"><KvTable :data="detail.legs" /></el-tab-pane>
          <el-tab-pane label="全部变量" name="vars"><KvTable :data="detail.variables" /></el-tab-pane>
        </el-tabs>
        <div class="muted">跨节点呼叫仅展示能可靠关联的数据，平台不推断完整业务呼叫关系。</div>
      </template>
    </div>

    <el-dialog v-model="hangupVisible" title="挂断通话" width="420px" append-to-body>
      <el-form label-width="80px">
        <el-form-item label="挂断原因">
          <el-select v-model="hangupCause" style="width: 100%">
            <el-option v-for="c in options.hangupCauses" :key="c" :label="c" :value="c" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="hangupVisible = false">取消</el-button>
        <el-button type="danger" @click="act('hangup', { cause: hangupCause }, () => (hangupVisible = false), true)">挂断</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="transferVisible" title="转接通话" width="460px" append-to-body>
      <el-form label-width="90px">
        <el-form-item label="目的地"><el-input v-model="transfer.destination" placeholder="分机或号码，如 1001" /></el-form-item>
        <el-form-item label="转接 Leg">
          <el-radio-group v-model="transfer.leg">
            <el-radio value="aleg">当前 Leg</el-radio>
            <el-radio value="bleg">对端 Leg</el-radio>
            <el-radio value="both">双方</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="拨号计划"><el-input v-model="transfer.dialplan" disabled /></el-form-item>
        <el-form-item label="Context"><el-input v-model="transfer.context" placeholder="留空使用 Channel 当前 context" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="transferVisible = false">取消</el-button>
        <el-button type="primary" @click="act('transfer', transfer, () => (transferVisible = false))">转接</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="recordVisible" title="录音控制" width="460px" append-to-body>
      <el-alert type="info" :closable="false" :title="`录音保存在 FreeSWITCH 主机目录 ${options.recordingDir}，平台不提供下载`" />
      <el-form label-width="90px" style="margin-top: 12px">
        <el-form-item label="文件名"><el-input v-model="recordFile" placeholder="留空自动生成，如 call-001.wav" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="act('record', { start: false, fileName: recordFile || null }, () => (recordVisible = false))">停止录音</el-button>
        <el-button type="primary" @click="act('record', { start: true, fileName: recordFile || null }, () => (recordVisible = false))">开始录音</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="setvarVisible" title="修改 Channel 变量" width="460px" append-to-body>
      <el-form label-width="80px">
        <el-form-item label="变量名">
          <el-select v-model="setvar.name" style="width: 100%" placeholder="仅允许系统设置中白名单内的变量">
            <el-option v-for="v in options.setvarWhitelist" :key="v" :label="v" :value="v" />
          </el-select>
        </el-form-item>
        <el-form-item label="当前值"><span class="mono">{{ detail?.variables?.[setvar.name] ?? '(未设置)' }}</span></el-form-item>
        <el-form-item label="新值"><el-input v-model="setvar.value" placeholder="留空表示清除" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="setvarVisible = false">取消</el-button>
        <el-button type="primary" :disabled="!setvar.name" @click="act('setvar', setvar, () => (setvarVisible = false))">保存</el-button>
      </template>
    </el-dialog>
  </el-drawer>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api, ApiError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { copyText, fmtTime } from '@/utils/format'
import KvTable from '@/components/KvTable.vue'

interface Detail {
  nodeId: number; nodeName: string; uuid: string; state: string; callState: string; direction: string
  callerNumber: string; callerName: string; destination: string; createdAt: string | null; answeredAt: string | null
  readCodec: string; writeCodec: string; otherLegUuid: string | null; bridgeUuid: string | null
  basic: Record<string, unknown>; codec: Record<string, unknown>; sip: Record<string, unknown>; rtp: Record<string, unknown>
  legs: Record<string, unknown>; variables: Record<string, unknown>
}

const props = defineProps<{ modelValue: boolean; nodeId: number; uuid: string }>()
const emit = defineEmits<{ 'update:modelValue': [boolean]; changed: [] }>()
const auth = useAuthStore()
const router = useRouter()
const detail = ref<Detail | null>(null)
const loading = ref(false)
const error = ref('')
const tab = ref('basic')
const currentUuid = ref('')
const options = reactive({ hangupCauses: [] as string[], setvarWhitelist: [] as string[], recordingDir: '' })
const hangupVisible = ref(false)
const hangupCause = ref('NORMAL_CLEARING')
const transferVisible = ref(false)
const transfer = reactive({ destination: '', leg: 'aleg', dialplan: 'XML', context: '' })
const recordVisible = ref(false)
const recordFile = ref('')
const setvarVisible = ref(false)
const setvar = reactive({ name: '', value: '' })

function onOpen() {
  currentUuid.value = props.uuid
  detail.value = null
  tab.value = 'basic'
  load()
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    detail.value = await api.get<Detail>(`/calls/${props.nodeId}/${currentUuid.value}`, undefined, true)
    if (!options.hangupCauses.length) Object.assign(options, await api.get('/calls/options', undefined, true))
  } catch (e) {
    detail.value = null
    error.value = e instanceof ApiError ? e.message : '查询失败'
  } finally {
    loading.value = false
  }
}

/** 打开通话追踪 / 通话诊断，并带上当前 Channel。 */
function goTool(path: string) {
  emit('update:modelValue', false)
  router.push({ path, query: { nodeId: String(props.nodeId), uuid: currentUuid.value } })
}

function jump(uuid: string) {
  currentUuid.value = uuid
  load()
}

async function act(action: string, body: object, done?: () => void, closeAfter = false) {
  try {
    const r = await api.post<string>(`/calls/${props.nodeId}/${currentUuid.value}/${action}`, body)
    ElMessage.success(`执行成功：${r}`)
    done?.()
    emit('changed')
    if (closeAfter) emit('update:modelValue', false)
    else load()
  } catch {
    /* 错误已提示或已取消确认 */
  }
}

async function copy(text: string) {
  if (await copyText(text)) ElMessage.success('已复制')
}
</script>

<style scoped>
.detail { display: flex; flex-direction: column; gap: 12px; }
.actions { margin-top: 4px; }
</style>
