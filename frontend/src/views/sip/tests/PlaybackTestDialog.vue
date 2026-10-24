<template>
  <el-dialog :model-value="modelValue" title="播放音频测试" width="560px" append-to-body
             @update:model-value="v => emit('update:modelValue', v)" @open="onOpen">
    <template v-if="row">
      <TargetInfo :row="row" />
      <el-form label-width="110px" style="margin-top: 12px" v-loading="!options">
        <el-form-item label="音频地址" required>
          <el-input v-model="form.audio" placeholder="/usr/share/freeswitch/sounds/test.wav" clearable />
          <div class="muted hint">
            文件需位于节点 <b>{{ row.nodeName }}</b> 的 FreeSWITCH 主机上，且 FreeSWITCH 进程有读取权限；
            不是浏览器所在电脑或平台服务器上的路径。建议使用 WAV。
            <template v-if="options?.httpAudio">节点已加载 mod_http_cache，也可填写 HTTP/HTTPS 地址（由节点下载）。</template>
            <template v-else>节点{{ options?.httpAudio === false ? '未加载 mod_http_cache' : '模块信息未知' }}，暂不支持远程地址。</template>
          </div>
        </el-form-item>
        <el-form-item label="播放次数">
          <el-input-number v-model="form.loops" :min="1" :max="options?.maxLoops ?? 100" />
          <span class="muted unit">总播放次数，填写 3 表示完整播放三遍</span>
        </el-form-item>
        <el-form-item label="振铃超时">
          <el-input-number v-model="form.ringTimeoutSec" :min="5" :max="options?.maxRingTimeoutSec ?? 60" />
          <span class="muted unit">秒</span>
        </el-form-item>
        <el-form-item label="最大测试时长">
          <el-input-number v-model="form.maxDurationSec" :min="10" :max="options?.maxDurationSec ?? 600" />
          <span class="muted unit">秒，达到后即使未播完也结束测试</span>
        </el-form-item>
        <el-form-item label="主叫名称">
          <el-input v-model="form.callerIdName" :placeholder="options?.callerIdName" clearable />
        </el-form-item>
        <el-form-item label="主叫号码">
          <el-input v-model="form.callerIdNumber" :placeholder="options?.callerIdNumber" clearable />
        </el-form-item>
      </el-form>
    </template>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="submitting" :disabled="!form.audio.trim()" @click="submit">发起测试</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api } from '@/api/http'
import { newRequestId } from '@/utils/format'
import type { RegistrationRow, SipTestOptions, SipTestTask } from '@/api/types'
import TargetInfo from './TargetInfo.vue'
import { toTarget } from './target'

const props = defineProps<{ modelValue: boolean; row: RegistrationRow | null }>()
const emit = defineEmits<{ 'update:modelValue': [boolean]; submitted: [SipTestTask] }>()

const options = ref<SipTestOptions | null>(null)
const submitting = ref(false)
const form = reactive({ audio: '', loops: 1, ringTimeoutSec: 30, maxDurationSec: 300, callerIdName: '', callerIdNumber: '' })
let requestId = ''

async function onOpen() {
  requestId = newRequestId()
  options.value = null
  if (!props.row) return
  options.value = await api.get<SipTestOptions>('/sip/tests/options', { nodeId: props.row.nodeId })
  form.ringTimeoutSec = options.value.defaultRingTimeoutSec
  form.maxDurationSec = options.value.defaultMaxDurationSec
}

async function submit() {
  if (!props.row) return
  submitting.value = true
  try {
    const task = await api.post<SipTestTask>('/sip/tests/playback', {
      target: toTarget(props.row), ...form, audio: form.audio.trim(), requestId
    })
    ElMessage.success(`测试 #${task.id} 命令已提交，正在呼叫终端`)
    emit('submitted', task)
    emit('update:modelValue', false)
  } catch {
    /* 已提示或已取消 */
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped>
.hint { line-height: 1.6; margin-top: 4px; font-size: 12px; }
.unit { margin-left: 8px; font-size: 12px; }
</style>
