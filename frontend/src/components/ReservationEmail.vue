<script setup lang="ts">
import { ref } from 'vue'
import { request, errorMessage } from '../lib/api'

interface Settings {
  available: boolean
  enabled: boolean
  maskedAddress: string | null
}
const path = '/reservations/email'
const settings = ref<Settings>()
const email = ref('')
const code = ref('')
const busy = ref(false)
const error = ref('')
const sent = ref(false)
const open = ref(false)

async function run(action: 'load' | 'code' | 'verify' | 'disable') {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    if (action === 'load') {
      settings.value = await request<Settings>(path)
    } else if (action === 'code') {
      await request(path + '/code', {
        method: 'POST',
        body: JSON.stringify({ email: email.value.trim() }),
      })
      sent.value = true
      code.value = ''
    } else if (action === 'verify') {
      settings.value = await request<Settings>(path + '/verify', {
        method: 'POST',
        body: JSON.stringify({ code: code.value.trim() }),
      })
      email.value = code.value = ''
      sent.value = false
    } else {
      await request(path, { method: 'DELETE' })
      settings.value = { available: settings.value!.available, enabled: false, maskedAddress: null }
    }
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    busy.value = false
  }
}
function toggle() {
  open.value = !open.value
  if (open.value) void run('load')
}
</script>

<template>
  <div class="email-settings">
    <el-button :aria-expanded="open" :disabled="busy" @click="toggle">
      {{ open ? '收起邮件设置' : '设置邮件提醒' }}
    </el-button>
    <div v-if="open" aria-live="polite">
      <el-alert v-if="error" type="error" :title="error" :closable="false" />
      <template v-if="settings">
        <p v-if="!settings.available" class="muted">当前未配置邮件服务，站内提醒仍可使用。</p>
        <template v-if="settings.enabled">
          <p>已绑定 {{ settings.maskedAddress }}。如需更换邮箱，请先停用。</p>
          <el-button :loading="busy" @click="run('disable')">停用邮件并解绑</el-button>
        </template>
        <template v-else-if="settings.available">
          <p class="muted">
            验证后，预约即将开始、未签到和超时取消时会发送邮件。邮件含教室、座位和预约时间。
          </p>
          <div class="email-row">
            <el-input
              v-model="email"
              aria-label="接收提醒的邮箱"
              type="email"
              placeholder="输入本人邮箱"
              :disabled="busy"
              maxlength="254"
              autocomplete="email"
              @input="sent = false"
            />
            <el-button :disabled="busy || !email.trim()" @click="run('code')">{{
              sent ? '重新发送' : '发送验证码'
            }}</el-button>
          </div>
          <p v-if="sent" class="muted">
            验证码已提交至邮件服务器，10 分钟内有效。请检查收件箱或垃圾邮件。
          </p>
          <div class="email-row">
            <el-input
              v-model="code"
              aria-label="邮箱验证码"
              placeholder="六位验证码"
              inputmode="numeric"
              maxlength="6"
              autocomplete="one-time-code"
              :disabled="busy"
            />
            <el-button
              type="primary"
              :disabled="busy || !/^[0-9]{6}$/.test(code)"
              @click="run('verify')"
              >验证并开启</el-button
            >
          </div>
        </template>
      </template>
    </div>
  </div>
</template>

<style scoped>
.email-settings {
  margin: 12px 0 18px;
  overflow-wrap: anywhere;
}
.email-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  max-width: 480px;
  margin-top: 12px;
}
.email-row .el-input {
  flex: 1 1 180px;
  min-width: 0;
}
</style>
