<script setup lang="ts">
/**
 * 会话工作台（左右联动的容器页）
 * ----------------------------------------------------------------
 * 布局：左 ConversationList（30%） + 右 ConversationDetail（70%）。
 *
 * 职责：
 *   1. 维护当前选中的会话对象，作为左右两栏的桥梁。
 *   2. 监听租户切换 -> 清空选中会话（多租户隔离）。
 *   3. 发消息后刷新左列表（让意图/风险回写结果在列表可见）。
 *
 * 这是三阶段咬合关系的可视化主舞台：
 *   - 选会话 -> 右栏看历史消息。
 *   - 发消息（或模拟客户发言）-> 后端自动跑意图识别 -> 左列表意图/风险列变色。
 * ----------------------------------------------------------------
 */
import { ref, watch } from 'vue'
import { useTenantStore } from '@/store/tenant'
import { useConversationStore } from '@/store/conversation'
import type { CsConversation } from '@/types/foundation'
import ConversationList from './ConversationList.vue'
import ConversationDetail from './ConversationDetail.vue'

const tenantStore = useTenantStore()
const conversationStore = useConversationStore()

// 当前选中的会话对象（传给详情组件）。
const selected = ref<CsConversation | null>(null)
const listRef = ref<InstanceType<typeof ConversationList>>()

/** 左栏选中会话 -> 更新当前选中 + 同步到 store。 */
function onSelect(conv: CsConversation): void {
  selected.value = conv
  conversationStore.setCurrentConversation(conv.id)
}

/** 详情组件发消息后 -> 刷新左列表（意图/风险可能已回写）。 */
async function onMessageSent(): Promise<void> {
  await listRef.value?.refresh()
  // 刷新后，如果当前选中的会话 id 仍在列表中，更新本地 selected 以同步最新分类。
  if (selected.value) {
    const updated = (listRef.value as unknown as { list?: CsConversation[] })?.list?.find(
      (c) => c.id === selected.value?.id,
    )
    if (updated) {
      selected.value = updated
    }
  }
}

// 租户切换 -> 清空选中会话（避免跨租户串数据）。
watch(
  () => tenantStore.currentTenantId,
  () => {
    selected.value = null
    conversationStore.reset()
  },
)
</script>

<template>
  <div class="workspace">
    <div class="left-pane">
      <ConversationList
        ref="listRef"
        :selected-id="selected?.id ?? null"
        @select="onSelect"
      />
    </div>
    <div class="right-pane">
      <ConversationDetail :conversation="selected" @message-sent="onMessageSent" />
    </div>
  </div>
</template>

<style scoped lang="scss">
.workspace {
  display: flex;
  height: 100%;
  gap: 12px;
  padding: 12px;
}
.left-pane {
  width: 32%;
  min-width: 320px;
  max-width: 460px;
}
.right-pane {
  flex: 1;
  min-width: 0;
}
</style>
