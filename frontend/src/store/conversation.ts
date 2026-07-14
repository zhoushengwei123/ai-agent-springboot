/**
 * 会话上下文 Store
 * ====================================================================
 * 职责：
 *   1. 维护会话工作台当前选中的会话 id（左栏列表 -> 右栏详情联动）。
 *   2. 缓存当前会话详情（消息流），减少详情页重复请求。
 *
 * 与 tenant store 的关系：
 *   会话强属于某个租户。切换租户时必须清空当前会话上下文，
 *   否则会出现“租户 A 的会话详情在租户 B 下展示”的越权隐患。
 *   清空动作由 ConversationWorkspace 组件监听 tenantId 变化时触发。
 * ====================================================================
 */
import { defineStore } from 'pinia'
import { ref } from 'vue'
import type { ConversationDetail } from '@/types/foundation'

export const useConversationStore = defineStore('conversation', () => {
  /** 当前选中的会话 id（来自左栏点击） */
  const currentConversationId = ref<number | null>(null)
  /** 当前会话详情缓存（含最近消息） */
  const currentDetail = ref<ConversationDetail | null>(null)
  /** 详情加载状态 */
  const loadingDetail = ref(false)

  /** 设置当前会话 id（不立即拉详情，由详情组件按需拉取） */
  function setCurrentConversation(conversationId: number | null): void {
    currentConversationId.value = conversationId
    if (conversationId == null) {
      currentDetail.value = null
    }
  }

  /** 更新缓存的会话详情 */
  function setDetail(detail: ConversationDetail | null): void {
    currentDetail.value = detail
  }

  /**
   * 清空会话上下文。
   * 切换租户 / 退出工作台时调用，保证多租户隔离。
   */
  function reset(): void {
    currentConversationId.value = null
    currentDetail.value = null
    loadingDetail.value = false
  }

  return {
    currentConversationId,
    currentDetail,
    loadingDetail,
    setCurrentConversation,
    setDetail,
    reset,
  }
})
