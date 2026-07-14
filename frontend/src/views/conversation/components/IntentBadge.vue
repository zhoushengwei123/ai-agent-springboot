<script setup lang="ts">
/**
 * 意图/风险/状态徽章组件
 * ----------------------------------------------------------------
 * 把“枚举值 -> 中文 + 颜色标签”的展示逻辑收口到一个组件。
 * 会话列表和详情都用它，避免重复的查表代码。
 *
 * 用法：
 *   <IntentBadge kind="intent" value="REFUND" />
 *   <IntentBadge kind="risk" value="HIGH" />
 * ----------------------------------------------------------------
 */
import { computed } from 'vue'
import { useEnumMeta } from '@/composables/useEnumMeta'

type BadgeKind = 'intent' | 'risk' | 'sentiment' | 'route' | 'conversationStatus' | 'hitStatus'

const props = defineProps<{
  /** 徽章类型，决定走哪个元数据表 */
  kind: BadgeKind
  /** 枚举原始值，可为 null（显示占位符） */
  value: string | null | undefined
  /** 是否展示为圆点（更紧凑），默认否 */
  dot?: boolean
}>()

const { intentTag, riskTag, sentimentTag, routeTag, hitStatusTag, conversationStatusTag } =
  useEnumMeta()

const meta = computed(() => {
  switch (props.kind) {
    case 'intent':
      return intentTag(props.value)
    case 'risk':
      return riskTag(props.value)
    case 'sentiment':
      return sentimentTag(props.value)
    case 'route':
      return routeTag(props.value)
    case 'hitStatus':
      return hitStatusTag(props.value)
    case 'conversationStatus':
      return conversationStatusTag(props.value)
  }
})
</script>

<template>
  <el-tag
    v-if="value"
    :type="meta.tagType"
    size="small"
    :effect="dot ? 'plain' : 'light'"
  >
    {{ meta.label }}
  </el-tag>
  <span v-else class="empty">—</span>
</template>

<style scoped>
.empty {
  color: #c0c4cc;
}
</style>
