<script setup lang="ts">
/**
 * 乘客端 Agent 对话工作区（F04/F05 原型闭环）。
 *
 * 这里用确定性的本地事件序列模拟 queued/running/token/completed，目的是先验收
 * 流式状态、引用、订单卡片和高危动作确认的 UI。后续接入后端时，只需把
 * simulateReply() 替换成 SSE reducer，视图结构和幂等/审批状态仍可复用。
 */
import { computed, nextTick, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'

type Message = { id: number; role: 'user' | 'assistant'; content: string; time: string; citations?: string[]; order?: boolean }
const threads = ref([
  { id: 'th-1001', title: '北京南站出行政策', time: '10:32' },
  { id: 'th-1000', title: '订单 A202607120086', time: '昨天' },
  { id: 'th-0998', title: '退票规则咨询', time: '周五' },
])
const currentThread = ref('th-1001')
const input = ref('')
const running = ref(false)
const runStage = ref('')
const messageArea = ref<HTMLElement>()
const messages = ref<Message[]>([
  { id: 1, role: 'assistant', content: '你好，我是出行助手。可以帮你查询订单、交通政策，或协助办理改签与退款。', time: '10:30' },
  { id: 2, role: 'user', content: '北京南站网约车上车点在哪里？', time: '10:31' },
  { id: 3, role: 'assistant', content: '北京南站网约车候客区位于地下停车场 B2 层东侧。到达层出站后，请跟随“网约车”标识前往；高峰时段建议预留 15 分钟。', time: '10:32', citations: ['《北京南站交通接驳指南》· 2026-06 版 · 第 3 页', '北京市交通委出行提示 · 7.2 节'] },
])
const suggestions = ['查询我的订单', '退票需要手续费吗？', '帮我转人工客服']
const statusText = computed(() => running.value ? runStage.value : '在线 · GLM 主模型')

async function scrollBottom(): Promise<void> {
  await nextTick()
  messageArea.value?.scrollTo({ top: messageArea.value.scrollHeight, behavior: 'smooth' })
}

async function send(content = input.value): Promise<void> {
  const value = content.trim()
  if (!value || running.value) return
  messages.value.push({ id: Date.now(), role: 'user', content: value, time: new Date().toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' }) })
  input.value = ''
  running.value = true
  runStage.value = '已排队 · 正在检查权限'
  await scrollBottom()
  await new Promise((resolve) => window.setTimeout(resolve, 450))
  runStage.value = value.includes('订单') ? '正在安全查询订单' : '正在检索交通政策'
  await new Promise((resolve) => window.setTimeout(resolve, 650))
  const order = value.includes('订单')
  messages.value.push({
    id: Date.now() + 1,
    role: 'assistant',
    content: order ? '已找到你最近的订单。手机号与司机信息已按权限脱敏；如需退款，我会先展示费用影响并请求你二次确认。' : value.includes('人工') ? '已为你发起人工服务请求，当前排队 2 人，预计等待约 3 分钟。' : '根据当前有效政策，发车前 30 分钟以上可在线申请退票，具体费用以订单确认页展示为准。',
    time: new Date().toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' }),
    citations: order ? undefined : ['《网络预约出租汽车服务规范》· 2026-05 版 · 4.1 节'],
    order,
  })
  running.value = false
  runStage.value = ''
  await scrollBottom()
}

async function requestRefund(): Promise<void> {
  await ElMessageBox.confirm('预计退款 ¥68.00，手续费 ¥2.00。提交后将进入审批流程，是否继续？', '高风险动作确认', { confirmButtonText: '确认并验证', cancelButtonText: '暂不处理', type: 'warning' })
  ElMessage.success('动作 A-20260712-0086 已提交，当前状态：等待审批')
}
</script>

<template>
  <div class="passenger-chat">
    <aside class="thread-panel">
      <div class="passenger-brand"><span>EA</span><div>出行智能助手<small>Passenger Agent</small></div></div>
      <el-button class="new-thread" type="primary" plain><el-icon><Plus /></el-icon>新建对话</el-button>
      <p class="side-caption">最近会话</p>
      <button v-for="thread in threads" :key="thread.id" :class="['thread', { active: currentThread === thread.id }]" @click="currentThread = thread.id">
        <el-icon><ChatLineRound /></el-icon><span>{{ thread.title }}<small>{{ thread.time }}</small></span>
      </button>
      <div class="privacy"><el-icon><Lock /></el-icon><span>隐私与记忆管理<small>你可以随时查看或删除长期记忆</small></span></div>
    </aside>

    <section class="chat-main">
      <header>
        <div><h2>出行智能助手</h2><p><span class="online" />{{ statusText }}</p></div>
        <div class="header-actions"><el-tag type="success" effect="plain">交通出行场景</el-tag><el-button circle><el-icon><MoreFilled /></el-icon></el-button></div>
      </header>

      <div ref="messageArea" class="messages">
        <div v-for="message in messages" :key="message.id" :class="['message-row', message.role]">
          <div v-if="message.role === 'assistant'" class="avatar ai">AI</div>
          <div class="message-content">
            <div class="bubble">{{ message.content }}</div>
            <article v-if="message.order" class="order-card">
              <div class="order-head"><span>进行中</span><strong>订单 A202607120086</strong><small>¥70.00</small></div>
              <div class="route"><b>北京南站</b><i /><b>首都机场 T3</b></div>
              <div class="order-meta"><span>今天 14:30</span><span>乘客 138****5201</span><span>司机 刘师傅 · 京A****8</span></div>
              <div class="order-actions"><el-button>查看详情</el-button><el-button type="danger" plain @click="requestRefund">申请退款</el-button></div>
            </article>
            <div v-if="message.citations" class="citations">
              <p><el-icon><Document /></el-icon>回答依据</p>
              <button v-for="citation in message.citations" :key="citation">{{ citation }}<el-icon><ArrowRight /></el-icon></button>
            </div>
            <div class="message-meta"><span>{{ message.time }}</span><template v-if="message.role === 'assistant'"><button title="复制"><el-icon><CopyDocument /></el-icon></button><button title="有帮助"><el-icon><CircleCheck /></el-icon></button></template></div>
          </div>
          <div v-if="message.role === 'user'" class="avatar user">周</div>
        </div>
        <div v-if="running" class="message-row assistant"><div class="avatar ai">AI</div><div class="thinking"><i /><i /><i /><span>{{ runStage }}</span></div></div>
      </div>

      <footer class="composer-wrap">
        <div class="suggestions"><button v-for="item in suggestions" :key="item" @click="send(item)">{{ item }}</button></div>
        <div class="composer"><el-button text circle><el-icon><Paperclip /></el-icon></el-button><textarea v-model="input" rows="1" placeholder="输入你的问题，Enter 发送…" @keydown.enter.exact.prevent="send()" /><el-button class="send" type="primary" circle :disabled="!input.trim() || running" @click="send()"><el-icon><Promotion /></el-icon></el-button></div>
        <p>AI 回答可能存在误差，高风险业务以确认页和人工审核结果为准</p>
      </footer>
    </section>
  </div>
</template>

<style scoped lang="scss">
.passenger-chat { height: 100%; display: grid; grid-template-columns: 270px 1fr; background: #eef3f5; color: #18303e; }
.thread-panel { padding: 22px 16px; background: #0a2636; color: white; display: flex; flex-direction: column; }
.passenger-brand { display: flex; align-items: center; gap: 11px; padding: 0 8px 24px; font-weight: 800; }
.passenger-brand > span { width: 38px; height: 38px; display: grid; place-items: center; border-radius: 11px; background: #35c6b4; color: #08313a; }
.passenger-brand small, .thread small, .privacy small { display: block; margin-top: 3px; color: #7896a5; font-size: 10px; font-weight: 500; }
.new-thread { width: 100%; --el-button-bg-color: rgba(53,198,180,.08); --el-button-border-color: rgba(53,198,180,.45); --el-button-text-color: #70dfd0; }
.side-caption { margin: 28px 10px 8px; color: #6f8c99; font-size: 11px; text-transform: uppercase; letter-spacing: .12em; }
.thread { width: 100%; border: 0; border-radius: 10px; padding: 12px 10px; background: transparent; color: #b8cbd3; display: flex; gap: 10px; text-align: left; cursor: pointer; }
.thread span { min-width: 0; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.thread.active, .thread:hover { background: rgba(53,198,180,.12); color: white; }
.privacy { margin-top: auto; padding: 15px 10px; border-top: 1px solid rgba(255,255,255,.08); display: flex; gap: 10px; color: #bed0d6; }
.chat-main { min-width: 0; display: flex; flex-direction: column; background: #f8fafb; }
header { height: 72px; padding: 0 30px; background: rgba(255,255,255,.94); border-bottom: 1px solid #e3eaee; display: flex; align-items: center; justify-content: space-between; }
header h2 { margin: 0 0 4px; font-size: 16px; } header p { margin: 0; color: #80919a; font-size: 11px; }
.online { display: inline-block; width: 7px; height: 7px; margin-right: 7px; border-radius: 50%; background: #35c98e; }
.header-actions { display: flex; align-items: center; gap: 10px; }
.messages { flex: 1; overflow-y: auto; padding: 32px max(24px, calc((100% - 820px) / 2)); }
.message-row { display: flex; gap: 12px; margin-bottom: 28px; align-items: flex-start; }.message-row.user { justify-content: flex-end; }
.avatar { width: 34px; height: 34px; flex: 0 0 auto; border-radius: 10px; display: grid; place-items: center; font-size: 11px; font-weight: 800; }.avatar.ai { background: #0f766e; color: white; }.avatar.user { background: #dbe8ec; color: #315462; }
.message-content { max-width: min(680px, 78%); }.bubble { padding: 14px 16px; border: 1px solid #e3eaed; border-radius: 5px 16px 16px; background: white; line-height: 1.8; box-shadow: 0 4px 16px rgba(23,57,72,.04); white-space: pre-wrap; }.user .bubble { border: 0; border-radius: 16px 5px 16px 16px; background: #0f766e; color: white; }
.message-meta { min-height: 24px; display: flex; align-items: center; gap: 6px; color: #9aabb3; font-size: 10px; }.message-meta button { border: 0; padding: 2px; background: transparent; color: #90a2aa; cursor: pointer; }
.citations, .order-card { margin-top: 9px; padding: 13px; border: 1px solid #dfe9ec; border-radius: 12px; background: #fff; }.citations p { margin: 0 0 8px; color: #6a818b; font-size: 11px; display: flex; gap: 6px; }.citations button { width: 100%; padding: 8px; border: 0; border-top: 1px solid #edf1f3; background: transparent; color: #315967; display: flex; justify-content: space-between; cursor: pointer; font-size: 12px; }
.order-head { display: grid; grid-template-columns: auto 1fr auto; align-items: center; gap: 9px; }.order-head span { padding: 3px 7px; border-radius: 20px; background: #e6f7f3; color: #0f766e; font-size: 10px; }.order-head small { font-size: 16px; font-weight: 800; }.route { margin: 18px 0 11px; display: flex; align-items: center; gap: 10px; }.route i { height: 1px; flex: 1; background: #b9cbd1; position: relative; }.route i::after { content: ''; position: absolute; right: 0; top: -3px; border-left: 5px solid #78919a; border-top: 3px solid transparent; border-bottom: 3px solid transparent; }.order-meta { display: flex; flex-wrap: wrap; gap: 12px; color: #71848c; font-size: 11px; }.order-actions { margin-top: 14px; padding-top: 12px; border-top: 1px solid #edf2f3; text-align: right; }
.thinking { min-height: 42px; padding: 12px 16px; border-radius: 5px 16px 16px; background: white; color: #758b95; }.thinking i { display: inline-block; width: 5px; height: 5px; margin-right: 4px; border-radius: 50%; background: #38bbaa; animation: bounce 1s infinite alternate; }.thinking i:nth-child(2) { animation-delay: .15s; }.thinking i:nth-child(3) { animation-delay: .3s; }.thinking span { margin-left: 7px; font-size: 11px; } @keyframes bounce { to { transform: translateY(-4px); opacity: .45; } }
.composer-wrap { padding: 0 max(24px, calc((100% - 820px) / 2)) 18px; }.suggestions { display: flex; gap: 8px; margin-bottom: 9px; overflow-x: auto; }.suggestions button { flex: 0 0 auto; border: 1px solid #dae5e9; border-radius: 20px; padding: 7px 12px; background: white; color: #52717d; cursor: pointer; }.composer { min-height: 56px; padding: 7px 9px; border: 1px solid #cddce1; border-radius: 16px; background: white; display: flex; align-items: center; box-shadow: 0 10px 30px rgba(24,57,71,.07); }.composer:focus-within { border-color: #21a999; box-shadow: 0 0 0 3px rgba(33,169,153,.1); }.composer textarea { flex: 1; resize: none; border: 0; outline: 0; padding: 10px; font: inherit; color: #18303e; }.composer .send { --el-color-primary: #0f766e; }.composer-wrap > p { margin: 8px 0 0; text-align: center; color: #9aabb2; font-size: 10px; }
@media (max-width: 760px) { .passenger-chat { grid-template-columns: 1fr; }.thread-panel { display: none; } header { padding: 0 16px; }.messages { padding: 22px 14px; }.message-content { max-width: 86%; }.composer-wrap { padding: 0 12px 10px; }.header-actions .el-tag { display: none; } }
</style>
