<script setup lang="ts">
/**
 * 会话列表（左栏）
 * ----------------------------------------------------------------
 * 职责：
 *   1. 拉取当前租户下的会话分页列表（GET /foundation/conversations）。
 *   2. 提供状态/风险/意图三个筛选器（直接对应后端 query 参数）。
 *   3. 点击某行 -> emit select，由父组件加载详情。
 *   4. 暴露 refresh() 给父组件，发消息后刷新列表以看到意图/风险回写效果。
 *
 * 设计要点：
 *   - 列表项直接展示会话的核心分类信息（状态/意图/风险/情绪），
 *     让阶段2的咬合点在列表层就可见。
 *   - 高风险行用浅红底高亮，引导客服优先处理。
 * ----------------------------------------------------------------
 */
import { ref, reactive, watch, onMounted } from 'vue'
import { pageConversations } from '@/api/foundation'
import { useTenantStore } from '@/store/tenant'
import { useEnumMeta } from '@/composables/useEnumMeta'
import { formatDateTime } from '@/utils/format'
import type { CsConversation, ConversationPageQuery } from '@/types/foundation'
import {
  CONVERSATION_STATUS_META,
  INTENT_META,
  RISK_META,
  type ConversationStatus,
  type IntentCode,
  type RiskLevel,
} from '@/constants/enums'
import IntentBadge from './components/IntentBadge.vue'
import NewConversationDialog from './components/NewConversationDialog.vue'

defineProps<{
  /** 当前选中的会话 id（高亮） */
  selectedId: number | null
}>()

const emit = defineEmits<{
  /** 选中某个会话 */
  (e: 'select', conversation: CsConversation): void
  /** 列表数据变化（如风险数量变化，供父组件刷新统计） */
  (e: 'refreshed'): void
}>()

const tenantStore = useTenantStore()
const { conversationStatusTag, intentTag, riskTag } = useEnumMeta()

const list = ref<CsConversation[]>([])
const total = ref(0)
const loading = ref(false)

// 筛选条件（直接对应后端 ConversationPageQuery）。
const filters = reactive<{
  status?: ConversationStatus
  riskLevel?: RiskLevel
  currentIntent?: IntentCode
}>({})

const pageNo = ref(1)
const pageSize = ref(20)

// 下拉选项：从 META 表的 key 生成，避免硬编码两份。
const statusOptions = Object.keys(CONVERSATION_STATUS_META) as ConversationStatus[]
const riskOptions = Object.keys(RISK_META) as RiskLevel[]
const intentOptions = Object.keys(INTENT_META) as IntentCode[]

// 新建会话对话框可见性。
const newDialogVisible = ref(false)

/** 拉取会话列表。tenantId 强制从全局 store 取，保证多租户隔离。 */
async function load(): Promise<void> {
  if (tenantStore.currentTenantId == null) {
    list.value = []
    total.value = 0
    return
  }
  loading.value = true
  try {
    const query: ConversationPageQuery = {
      tenantId: tenantStore.currentTenantId,
      pageNo: pageNo.value,
      pageSize: pageSize.value,
      ...filters,
    }
    const res = await pageConversations(query)
    list.value = res.records
    total.value = res.total
    emit('refreshed')
  } finally {
    loading.value = false
  }
}

/** 父组件可通过 ref 调用此方法刷新（发消息后）。 */
function refresh(): Promise<void> {
  return load()
}

/** 筛选条件变化 -> 回到第一页重新加载。 */
function onFilterChange(): void {
  pageNo.value = 1
  load()
}

function onRowClick(c: CsConversation): void {
  emit('select', c)
}

/** 高风险行：riskLevel 为 HIGH/CRITICAL 时高亮。 */
function isHighRisk(c: CsConversation): boolean {
  return c.riskLevel === 'HIGH' || c.riskLevel === 'CRITICAL'
}

/** 新建会话成功后：回到第一页加载，并选中新建的会话。 */
function onCreated(conv: CsConversation): void {
  newDialogVisible.value = false
  pageNo.value = 1
  load().then(() => {
    emit('select', conv)
  })
}

// 监听租户切换 -> 清空筛选并重新加载（多租户隔离）。
watch(
  () => tenantStore.currentTenantId,
  () => {
    filters.status = undefined
    filters.riskLevel = undefined
    filters.currentIntent = undefined
    pageNo.value = 1
    load()
  },
)

onMounted(load)

defineExpose({ refresh })
</script>

<template>
  <div class="conv-list cs-card">
    <!-- 顶部：标题 + 新建按钮 -->
    <div class="list-header">
      <span class="title">会话列表</span>
      <el-button type="primary" size="small" @click="newDialogVisible = true">
        <el-icon><Plus /></el-icon>
        <span>新建会话</span>
      </el-button>
    </div>

    <!-- 筛选区 -->
    <div class="filters">
      <el-select
        v-model="filters.status"
        placeholder="状态"
        clearable
        size="small"
        @change="onFilterChange"
      >
        <el-option
          v-for="s in statusOptions"
          :key="s"
          :label="conversationStatusTag(s).label"
          :value="s"
        />
      </el-select>
      <el-select
        v-model="filters.riskLevel"
        placeholder="风险"
        clearable
        size="small"
        @change="onFilterChange"
      >
        <el-option
          v-for="r in riskOptions"
          :key="r"
          :label="riskTag(r).label"
          :value="r"
        />
      </el-select>
      <el-select
        v-model="filters.currentIntent"
        placeholder="意图"
        clearable
        size="small"
        @change="onFilterChange"
      >
        <el-option
          v-for="i in intentOptions"
          :key="i"
          :label="intentTag(i).label"
          :value="i"
        />
      </el-select>
    </div>

    <!-- 列表区 -->
    <div v-loading="loading" class="list-body">
      <el-empty v-if="!loading && list.length === 0" description="暂无会话" />

      <div
        v-for="c in list"
        :key="c.id"
        :class="['conv-item', { active: c.id === selectedId, risk: isHighRisk(c) }]"
        @click="onRowClick(c)"
      >
        <div class="item-top">
          <span class="conv-no text-ellipsis">{{ c.conversationNo }}</span>
          <IntentBadge kind="conversationStatus" :value="c.conversationStatus" />
        </div>
        <div class="item-badges">
          <IntentBadge kind="intent" :value="c.currentIntent" />
          <IntentBadge kind="risk" :value="c.riskLevel" />
          <IntentBadge kind="sentiment" :value="c.sentiment" />
        </div>
        <div class="item-foot">
          <span class="text-ellipsis muted">客户 #{{ c.customerId }}</span>
          <span class="muted">{{ formatDateTime(c.lastMessageAt) }}</span>
        </div>
      </div>
    </div>

    <!-- 分页 -->
    <div class="list-pager">
      <el-pagination
        v-model:current-page="pageNo"
        v-model:page-size="pageSize"
        :total="total"
        :page-sizes="[10, 20, 50]"
        layout="total, prev, pager, next"
        small
        @current-change="load"
        @size-change="load"
      />
    </div>

    <!-- 新建会话对话框 -->
    <NewConversationDialog
      v-model="newDialogVisible"
      @created="onCreated"
    />
  </div>
</template>

<style scoped lang="scss">
.conv-list {
  height: 100%;
  display: flex;
  flex-direction: column;
}
.list-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 14px;
  border-bottom: 1px solid #f0f0f0;
  .title {
    font-weight: 600;
    font-size: 15px;
  }
}
.filters {
  display: flex;
  gap: 6px;
  padding: 10px 14px;
  border-bottom: 1px solid #f0f0f0;
  .el-select {
    flex: 1;
    min-width: 0;
  }
}
.list-body {
  flex: 1;
  overflow-y: auto;
  padding: 6px;
}
.conv-item {
  padding: 10px 12px;
  border-radius: 6px;
  cursor: pointer;
  margin-bottom: 4px;
  transition: background 0.15s;
  &:hover {
    background: #f5f7fa;
  }
  &.active {
    background: #ecf5ff;
    border-left: 3px solid #409eff;
  }
  &.risk {
    background: #fef0f0;
    &:hover {
      background: #fde2e2;
    }
  }
}
.item-top {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 6px;
  margin-bottom: 6px;
}
.conv-no {
  font-weight: 600;
  font-size: 13px;
}
.item-badges {
  display: flex;
  gap: 4px;
  flex-wrap: wrap;
  margin-bottom: 6px;
}
.item-foot {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
  .muted {
    color: #909399;
  }
}
.list-pager {
  padding: 8px 14px;
  border-top: 1px solid #f0f0f0;
  display: flex;
  justify-content: center;
}
.muted {
  color: #909399;
}
</style>
