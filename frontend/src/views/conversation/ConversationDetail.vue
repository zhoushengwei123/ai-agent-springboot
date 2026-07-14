<script setup lang="ts">
/**
 * 会话详情（右栏）
 * ----------------------------------------------------------------
 * 职责：
 *   1. 加载选中会话的详情（含最近消息）：GET /foundation/conversations/{id}。
 *   2. 展示会话元信息（状态/意图/风险/情绪/路由建议）。
 *   3. 消息流：用 MessageBubble 按发送方左右布局展示。
 *   4. 发消息框：输入正文 -> POST /foundation/messages（senderType=AGENT）。
 *
 * ★ 核心咬合点可视化：
 *   发送消息后，addMessage 内部会自动跑阶段2意图识别并写回，
 *   这里发完后同时刷新“会话元信息”和“消息流”，
 *   让客服立刻看到这条消息被识别出的意图/风险标签。
 *   （消息列表 ConversationList 的对应行也会被父组件同步刷新。）
 * ----------------------------------------------------------------
 */
import { ref, watch, nextTick } from 'vue'
import { ElMessage } from 'element-plus'
import { getConversationDetail, addMessage } from '@/api/foundation'
import { useTenantStore } from '@/store/tenant'
import type { ConversationDetail, CsConversation } from '@/types/foundation'
import IntentBadge from './components/IntentBadge.vue'
import MessageBubble from './components/MessageBubble.vue'

const props = defineProps<{
  /** 当前选中的会话（由列表传入，用于触发详情加载） */
  conversation: CsConversation | null
}>()

const emit = defineEmits<{
  /** 发送消息后通知父组件（父组件刷新列表以同步意图/风险变化） */
  (e: 'messageSent'): void
}>()

const tenantStore = useTenantStore()

const detail = ref<ConversationDetail | null>(null)
const loading = ref(false)
const messageBoxRef = ref<HTMLDivElement>()

// 发消息输入。
const draft = ref('')
const sending = ref(false)

/** 加载会话详情。 */
async function loadDetail(conversationId: number): Promise<void> {
  if (tenantStore.currentTenantId == null) return
  loading.value = true
  try {
    detail.value = await getConversationDetail(
      conversationId,
      tenantStore.currentTenantId,
      50,
    )
    await scrollToBottom()
  } finally {
    loading.value = false
  }
}

/** 只刷新会话元信息（发消息后调用，看意图/风险回写）。 */
async function refreshConversationMeta(): Promise<void> {
  if (!detail.value) return
  if (tenantStore.currentTenantId == null) return
  // 重新拉详情：拿到最新的 conversation 字段和追加的消息。
  detail.value = await getConversationDetail(
    detail.value.conversation.id,
    tenantStore.currentTenantId,
    50,
  )
  await scrollToBottom()
}

/** 消息流滚到底部（展示最新消息）。 */
async function scrollToBottom(): Promise<void> {
  await nextTick()
  if (messageBoxRef.value) {
    messageBoxRef.value.scrollTop = messageBoxRef.value.scrollHeight
  }
}

/** 发送一条客服消息。 */
async function onSend(): Promise<void> {
  if (!detail.value) return
  const text = draft.value.trim()
  if (!text) return
  if (tenantStore.currentTenantId == null) return

  sending.value = true
  try {
    // senderType=AGENT 表示客服侧发言；senderId 暂用 1（当前无登录态，预留）。
    await addMessage({
      tenantId: tenantStore.currentTenantId,
      conversationId: detail.value.conversation.id,
      senderType: 'AGENT',
      senderId: 1,
      contentText: text,
    })
    draft.value = ''
    ElMessage.success('已发送')
    // 刷新详情：看到刚发的消息 + 阶段2回写（如果这条消息触发了客户再回复场景）。
    await refreshConversationMeta()
    // 通知父组件刷新列表（意图/风险可能已变化）。
    emit('messageSent')
  } finally {
    sending.value = false
  }
}

/** 模拟客户发言（用于演示咬合点：发一条客户消息触发意图识别）。 */
async function onSimulateCustomer(): Promise<void> {
  if (!detail.value) return
  const text = draft.value.trim()
  if (!text) return
  if (tenantStore.currentTenantId == null) return

  sending.value = true
  try {
    await addMessage({
      tenantId: tenantStore.currentTenantId,
      conversationId: detail.value.conversation.id,
      senderType: 'CUSTOMER',
      contentText: text,
    })
    draft.value = ''
    await refreshConversationMeta()
    // 客户消息会触发意图识别写回 conversation，这里刷新列表让分类变化可见。
    emit('messageSent')
  } finally {
    sending.value = false
  }
}

// 选中会话变化 -> 加载详情。
watch(
  () => props.conversation?.id,
  (id) => {
    if (id != null) {
      loadDetail(id)
    } else {
      detail.value = null
    }
  },
  { immediate: true },
)
</script>

<template>
  <div class="conv-detail cs-card">
    <!-- 未选中会话时的占位 -->
    <div v-if="!conversation" class="empty-state">
      <el-empty description="请从左侧选择一个会话" />
    </div>

    <template v-else>
      <!-- 会话元信息 -->
      <div class="meta-bar">
        <div class="meta-left">
          <span class="conv-no">{{ conversation.conversationNo }}</span>
          <IntentBadge kind="conversationStatus" :value="conversation.conversationStatus" />
          <IntentBadge kind="intent" :value="conversation.currentIntent" />
          <IntentBadge kind="risk" :value="conversation.riskLevel" />
          <IntentBadge kind="sentiment" :value="conversation.sentiment" />
        </div>
        <div class="meta-right muted">
          渠道 {{ conversation.channelType }} · 客户 #{{ conversation.customerId }}
        </div>
      </div>

      <!-- 消息流 -->
      <div ref="messageBoxRef" v-loading="loading" class="message-box">
        <el-empty
          v-if="!loading && detail && detail.recentMessages.length === 0"
          description="暂无消息"
        />
        <MessageBubble
          v-for="m in detail?.recentMessages ?? []"
          :key="m.id"
          :message="m"
        />
      </div>

      <!-- 发消息框 -->
      <div class="composer">
        <el-input
          v-model="draft"
          type="textarea"
          :rows="2"
          resize="none"
          placeholder="输入消息，回车发送（Ctrl+Enter 模拟客户发言，用于演示意图识别）"
          @keydown.enter.exact.prevent="onSend"
          @keydown.ctrl.enter="onSimulateCustomer"
        />
        <div class="composer-actions">
          <el-button size="small" @click="onSimulateCustomer" :disabled="sending || !draft.trim()">
            模拟客户发言
          </el-button>
          <el-button type="primary" size="small" @click="onSend" :disabled="sending || !draft.trim()">
            发送（客服）
          </el-button>
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped lang="scss">
.conv-detail {
  height: 100%;
  display: flex;
  flex-direction: column;
}
.empty-state {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
}
.meta-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 10px 14px;
  border-bottom: 1px solid #f0f0f0;
  flex-wrap: wrap;
  gap: 6px;
}
.meta-left {
  display: flex;
  align-items: center;
  gap: 6px;
}
.conv-no {
  font-weight: 600;
  margin-right: 4px;
}
.muted {
  color: #909399;
  font-size: 12px;
}
.message-box {
  flex: 1;
  overflow-y: auto;
  padding: 14px;
}
.composer {
  border-top: 1px solid #f0f0f0;
  padding: 10px 14px;
}
.composer-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 8px;
}
</style>
