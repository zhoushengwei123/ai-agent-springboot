<script setup lang="ts">
/**
 * 消息气泡组件
 * ----------------------------------------------------------------
 * 根据发送方类型（senderType）决定气泡左右位置和配色：
 *   - CUSTOMER：靠左，灰色气泡（客户发言）。
 *   - AGENT/BOT：靠右，蓝色气泡（我方回复）。
 *   - SYSTEM：居中，纯文字（系统提示）。
 *
 * 若该消息带 intentCode/riskLevel（阶段2回写），在气泡下方展示小标签，
 * 让“发消息 -> 意图自动识别”这条咬合关系在 UI 上可见。
 * ----------------------------------------------------------------
 */
import { computed } from 'vue'
import { formatDateTime } from '@/utils/format'
import type { CsMessage } from '@/types/foundation'
import IntentBadge from './IntentBadge.vue'

const props = defineProps<{
  message: CsMessage
}>()

// 发送方位置归类：客户左、我方右、系统居中。
type Align = 'left' | 'right' | 'center'

const align = computed<Align>(() => {
  switch (props.message.senderType) {
    case 'CUSTOMER':
      return 'left'
    case 'AGENT':
    case 'BOT':
      return 'right'
    case 'SYSTEM':
      return 'center'
    default:
      return 'left'
  }
})

// 发送方中文显示名。
const senderLabel = computed(() => {
  switch (props.message.senderType) {
    case 'CUSTOMER':
      return '客户'
    case 'AGENT':
      return '客服'
    case 'BOT':
      return 'AI'
    case 'SYSTEM':
      return '系统'
    default:
      return props.message.senderType
  }
})
</script>

<template>
  <div :class="['msg-row', `align-${align}`]">
    <div class="bubble-wrap">
      <div class="meta">
        <span class="sender">{{ senderLabel }}</span>
        <span class="time">{{ formatDateTime(message.createdAt) }}</span>
      </div>
      <div :class="['bubble', align]">
        {{ message.contentText }}
      </div>
      <!-- 阶段2咬合点可视化：展示这条消息被识别出的意图和风险 -->
      <div v-if="message.intentCode || message.riskLevel" class="badges">
        <IntentBadge v-if="message.intentCode" kind="intent" :value="message.intentCode" />
        <IntentBadge v-if="message.riskLevel" kind="risk" :value="message.riskLevel" />
      </div>
    </div>
  </div>
</template>

<style scoped lang="scss">
.msg-row {
  display: flex;
  margin-bottom: 14px;
}
.align-left {
  justify-content: flex-start;
}
.align-right {
  justify-content: flex-end;
}
.align-center {
  justify-content: center;
}
.bubble-wrap {
  max-width: 70%;
}
.meta {
  font-size: 12px;
  color: #909399;
  margin-bottom: 4px;
  display: flex;
  gap: 8px;
}
.align-right .meta {
  justify-content: flex-end;
}
.sender {
  font-weight: 600;
}
.bubble {
  padding: 8px 12px;
  border-radius: 8px;
  font-size: 14px;
  line-height: 1.5;
  word-break: break-word;
  white-space: pre-wrap;
}
.bubble.left {
  background: #f4f4f5;
  color: #303133;
  border-top-left-radius: 2px;
}
.bubble.right {
  background: #409eff;
  color: #fff;
  border-top-right-radius: 2px;
}
.badges {
  margin-top: 4px;
  display: flex;
  gap: 4px;
}
.align-right .badges {
  justify-content: flex-end;
}
</style>
