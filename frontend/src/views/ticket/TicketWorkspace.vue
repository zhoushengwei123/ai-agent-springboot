<script setup lang="ts">
/**
 * 工单看板（阶段 5 工单自动分流）
 * ----------------------------------------------------------------
 * 对应后端：
 *   GET  /api/v1/cs/foundation/tickets   工单列表（只读，阶段1提供）
 *   GET  /api/v1/cs/tickets/{id}         工单聚合详情（含分配历史/事件流/SLA）
 *   POST /api/v1/cs/tickets/route        单个分流
 *   POST /api/v1/cs/tickets/route-open   批量分流 OPEN 工单
 *
 * 布局：
 *   顶部工具条：批量分流按钮 + 状态过滤 + 分页
 *   左：工单列表（复用阶段1的 pageTickets）
 *   右：选中工单的详情（分配历史/事件流/SLA 时间线）+ 单个分流按钮
 *
 * 设计要点：
 *   工单列表来自阶段1的只读接口（后端分流Controller没提供list端点），
 *   分流和详情查聚合接口走阶段5。两个接口配合展示完整工单生命周期。
 * ----------------------------------------------------------------
 */
import { ref, watch, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { pageTickets, getTicketDetail, routeTicket, routeOpenTickets } from '@/api'
import { useTenantStore } from '@/store/tenant'
import { useEnumMeta } from '@/composables/useEnumMeta'
import { formatDateTime } from '@/utils/format'
import type { CsTicket, TicketPageQuery } from '@/types/foundation'
import type { TicketDetail } from '@/types/ticket'
import IntentBadge from '@/views/conversation/components/IntentBadge.vue'

const tenantStore = useTenantStore()
const {
  ticketStatusTag,
  ticketPriorityTag,
  assignmentTypeTag,
  slaTypeLabel,
  slaStatusTag,
  operatorTypeLabel,
} = useEnumMeta()

/* ----------------------------- 工单列表 ----------------------------- */
const list = ref<CsTicket[]>([])
const total = ref(0)
const loading = ref(false)
const pageNo = ref(1)
const pageSize = ref(20)
const statusFilter = ref<string>('')

const selected = ref<CsTicket | null>(null)
const detail = ref<TicketDetail | null>(null)
const detailLoading = ref(false)

/** 加载工单列表。 */
async function loadList(): Promise<void> {
  if (tenantStore.currentTenantId == null) return
  loading.value = true
  try {
    const query: TicketPageQuery = {
      tenantId: tenantStore.currentTenantId,
      pageNo: pageNo.value,
      pageSize: pageSize.value,
      status: statusFilter.value || undefined,
    }
    const res = await pageTickets(query)
    list.value = res.records
    total.value = res.total
  } finally {
    loading.value = false
  }
}

/** 选中工单 -> 加载聚合详情。 */
async function onSelect(t: CsTicket): Promise<void> {
  selected.value = t
  await loadDetail(t.id)
}

async function loadDetail(ticketId: number): Promise<void> {
  if (tenantStore.currentTenantId == null) return
  detailLoading.value = true
  try {
    detail.value = await getTicketDetail(ticketId, tenantStore.currentTenantId)
  } finally {
    detailLoading.value = false
  }
}

/* ----------------------------- 分流操作 ----------------------------- */
const routing = ref(false)

/** 单个分流。 */
async function onRoute(t: CsTicket, force = false): Promise<void> {
  if (tenantStore.currentTenantId == null) return
  routing.value = true
  try {
    const res = await routeTicket({
      tenantId: tenantStore.currentTenantId,
      ticketId: t.id,
      forceReroute: force,
      operatorId: 1,
    })
    // 根据结果给提示。
    if (res.routingStatus === 'ROUTED') {
      ElMessage.success(`已分流到 ${res.queueName ?? '队列'} / 客服 ${res.agentName ?? '—'}`)
    } else if (res.routingStatus === 'SKIPPED') {
      ElMessage.info(`已跳过：${res.reason ?? '不符合分流条件'}`)
    } else {
      ElMessage.warning(`分流失败：${res.reason ?? '未知原因'}`)
    }
    // 刷新详情和列表。
    await loadDetail(t.id)
    await loadList()
  } finally {
    routing.value = false
  }
}

/** 批量分流 OPEN 工单。 */
async function onBatchRoute(): Promise<void> {
  if (tenantStore.currentTenantId == null) return
  try {
    await ElMessageBox.confirm(
      '将批量分流当前租户下所有 OPEN 状态的工单，是否继续？',
      '批量分流确认',
      { type: 'warning' },
    )
  } catch {
    return // 用户取消
  }
  routing.value = true
  try {
    const res = await routeOpenTickets({
      tenantId: tenantStore.currentTenantId,
      status: 'OPEN',
      limit: 100,
      operatorId: 1,
    })
    ElMessage.success(
      `扫描 ${res.scannedCount}，分流 ${res.routedCount}，跳过 ${res.skippedCount}，失败 ${res.failedCount}`,
    )
    await loadList()
  } finally {
    routing.value = false
  }
}

function onFilterChange(): void {
  pageNo.value = 1
  loadList()
}

// 租户切换 -> 重新加载。
watch(
  () => tenantStore.currentTenantId,
  () => {
    selected.value = null
    detail.value = null
    loadList()
  },
)

onMounted(loadList)
</script>

<template>
  <div class="page-container ticket-workspace">
    <div class="layout">
      <!-- 左：工单列表 -->
      <div class="left cs-card">
        <div class="card-head">
          <span class="title">工单列表</span>
          <el-button type="primary" size="small" :loading="routing" @click="onBatchRoute">
            <el-icon><Promotion /></el-icon><span>批量分流</span>
          </el-button>
        </div>
        <div class="filter-bar">
          <el-select
            v-model="statusFilter"
            placeholder="状态筛选"
            clearable
            size="small"
            @change="onFilterChange"
          >
            <el-option label="待分配 (OPEN)" value="OPEN" />
            <el-option label="已分配 (ASSIGNED)" value="ASSIGNED" />
            <el-option label="待客户回复" value="PENDING_CUSTOMER" />
            <el-option label="待内部处理" value="PENDING_INTERNAL" />
          </el-select>
        </div>
        <div v-loading="loading" class="list-body">
          <el-empty v-if="!loading && list.length === 0" description="暂无工单" />
          <div
            v-for="t in list"
            :key="t.id"
            :class="['ticket-item', { active: selected?.id === t.id }]"
            @click="onSelect(t)"
          >
            <div class="t-top">
              <span class="t-no text-ellipsis">{{ t.ticketNo }}</span>
              <IntentBadge kind="risk" :value="t.riskLevel" />
            </div>
            <div class="t-title text-ellipsis">{{ t.title || '（无标题）' }}</div>
            <div class="t-badges">
              <el-tag size="small" :type="ticketStatusTag(t.ticketStatus).tagType">
                {{ ticketStatusTag(t.ticketStatus).label }}
              </el-tag>
              <el-tag size="small" :type="ticketPriorityTag(t.priority).tagType" effect="plain">
                {{ ticketPriorityTag(t.priority).label }}
              </el-tag>
              <el-tag v-if="t.escalated" size="small" type="danger" effect="plain">已升级</el-tag>
            </div>
            <div class="t-foot muted small">{{ formatDateTime(t.createdAt) }}</div>
          </div>
        </div>
        <div class="pager">
          <el-pagination
            v-model:current-page="pageNo"
            v-model:page-size="pageSize"
            :total="total"
            layout="total, prev, pager, next"
            small
            @current-change="loadList"
          />
        </div>
      </div>

      <!-- 右：工单详情 -->
      <div class="right cs-card" v-loading="detailLoading">
        <el-empty v-if="!selected" description="请从左侧选择一个工单" />

        <template v-else>
          <!-- 详情头部 -->
          <div class="detail-head">
            <div class="head-left">
              <span class="d-no">{{ selected.ticketNo }}</span>
              <el-tag size="small" :type="ticketStatusTag(selected.ticketStatus).tagType">
                {{ ticketStatusTag(selected.ticketStatus).label }}
              </el-tag>
              <IntentBadge kind="risk" :value="selected.riskLevel" />
              <IntentBadge kind="sentiment" :value="selected.sentiment" />
            </div>
            <div class="head-right">
              <el-button
                size="small"
                :loading="routing"
                :disabled="selected.ticketStatus !== 'OPEN' && selected.ticketStatus !== 'ASSIGNED'"
                @click="onRoute(selected, selected.ticketStatus === 'ASSIGNED')"
              >
                <el-icon><Promotion /></el-icon>
                {{ selected.ticketStatus === 'OPEN' ? '分流此工单' : '重新分流' }}
              </el-button>
            </div>
          </div>

          <div class="detail-title">{{ selected.title || '（无标题）' }}</div>
          <div class="detail-meta muted small">
            类型 {{ selected.ticketType }} · 客户 #{{ selected.customerId }}
            · 队列 {{ selected.assignedQueueId ?? '—' }} · 客服 {{ selected.assignedAgentId ?? '—' }}
          </div>

          <div v-if="detail" class="detail-body">
            <!-- 分配历史 -->
            <div class="section">
              <div class="section-title">分配历史（{{ detail.assignments.length }}）</div>
              <el-empty
                v-if="detail.assignments.length === 0"
                description="暂无分配记录"
                :image-size="40"
              />
              <div v-else class="timeline">
                <div
                  v-for="a in detail.assignments"
                  :key="a.id"
                  class="timeline-item"
                >
                  <div class="t-dot" :class="assignmentTypeTag(a.assignmentType).tagType" />
                  <div class="t-content">
                    <div class="t-line">
                      <el-tag size="small" :type="assignmentTypeTag(a.assignmentType).tagType">
                        {{ assignmentTypeTag(a.assignmentType).label }}
                      </el-tag>
                      <span class="small">
                        队列 #{{ a.toQueueId ?? '—' }} → 客服 #{{ a.toAgentId ?? '—' }}
                      </span>
                    </div>
                    <div class="t-reason small muted">{{ a.assignmentReason || '—' }}</div>
                    <div class="t-time small muted">{{ formatDateTime(a.assignedAt) }}</div>
                  </div>
                </div>
              </div>
            </div>

            <!-- SLA -->
            <div class="section">
              <div class="section-title">SLA 时效（{{ detail.slas.length }}）</div>
              <el-empty v-if="detail.slas.length === 0" description="暂无 SLA" :image-size="40" />
              <div v-else class="sla-grid">
                <div v-for="s in detail.slas" :key="s.id" class="sla-card">
                  <div class="sla-head">
                    <span class="sla-type">{{ slaTypeLabel(s.slaType) }}</span>
                    <el-tag size="small" :type="slaStatusTag(s.slaStatus).tagType">
                      {{ slaStatusTag(s.slaStatus).label }}
                    </el-tag>
                  </div>
                  <div class="sla-detail small muted">
                    <div>截止：{{ formatDateTime(s.dueAt) }}</div>
                    <div v-if="s.metAt">达成：{{ formatDateTime(s.metAt) }}</div>
                    <div v-if="s.breachMinutes">超时 {{ s.breachMinutes }} 分钟</div>
                  </div>
                </div>
              </div>
            </div>

            <!-- 事件流 -->
            <div class="section">
              <div class="section-title">事件流（{{ detail.events.length }}）</div>
              <el-empty v-if="detail.events.length === 0" description="暂无事件" :image-size="40" />
              <div v-else class="timeline">
                <div v-for="e in detail.events" :key="e.id" class="timeline-item">
                  <div class="t-dot info" />
                  <div class="t-content">
                    <div class="t-line">
                      <strong>{{ e.eventType }}</strong>
                      <span v-if="e.fromStatus" class="small muted">
                        {{ e.fromStatus }} → {{ e.toStatus }}
                      </span>
                      <span class="small muted">
                        {{ operatorTypeLabel(e.operatorType) }}
                        <template v-if="e.operatorId">#{{ e.operatorId }}</template>
                      </span>
                    </div>
                    <div class="t-reason small">{{ e.eventSummary || '—' }}</div>
                    <div class="t-time small muted">{{ formatDateTime(e.createdAt) }}</div>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </template>
      </div>
    </div>
  </div>
</template>

<style scoped lang="scss">
.ticket-workspace {
  padding: 16px;
}
.layout {
  display: flex;
  gap: 16px;
  height: 100%;
}
.left {
  width: 360px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
}
.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 14px;
  border-bottom: 1px solid #f0f0f0;
  .title {
    font-weight: 600;
    font-size: 14px;
  }
}
.filter-bar {
  padding: 10px 14px;
  border-bottom: 1px solid #f0f0f0;
}
.list-body {
  flex: 1;
  overflow-y: auto;
  padding: 6px;
}
.ticket-item {
  padding: 10px 12px;
  border-radius: 6px;
  cursor: pointer;
  margin-bottom: 4px;
  &:hover {
    background: #f5f7fa;
  }
  &.active {
    background: #ecf5ff;
    border-left: 3px solid #409eff;
  }
}
.t-top {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 6px;
  margin-bottom: 4px;
}
.t-no {
  font-weight: 600;
  font-size: 13px;
}
.t-title {
  font-size: 13px;
  color: #606266;
  margin-bottom: 6px;
}
.t-badges {
  display: flex;
  gap: 4px;
  flex-wrap: wrap;
  margin-bottom: 4px;
}
.t-foot {
  font-size: 11px;
}
.pager {
  padding: 8px;
  border-top: 1px solid #f0f0f0;
  display: flex;
  justify-content: center;
}
.right {
  flex: 1;
  min-width: 0;
  padding: 16px;
  overflow-y: auto;
}
.detail-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 8px;
}
.head-left {
  display: flex;
  align-items: center;
  gap: 8px;
}
.d-no {
  font-weight: 700;
  font-size: 16px;
}
.detail-title {
  font-size: 14px;
  color: #303133;
  margin-bottom: 4px;
}
.detail-meta {
  margin-bottom: 16px;
}
.section {
  margin-bottom: 20px;
}
.section-title {
  font-weight: 600;
  font-size: 13px;
  color: #606266;
  margin-bottom: 10px;
  padding-bottom: 6px;
  border-bottom: 1px solid #f5f5f5;
}
.timeline {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.timeline-item {
  display: flex;
  gap: 10px;
}
.t-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  margin-top: 6px;
  flex-shrink: 0;
  background: #909399;
  &.success {
    background: #67c23a;
  }
  &.primary {
    background: #409eff;
  }
  &.danger {
    background: #f56c6c;
  }
}
.t-content {
  flex: 1;
  min-width: 0;
}
.t-line {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 2px;
}
.t-reason {
  color: #606266;
  margin-bottom: 2px;
}
.t-time {
  font-size: 11px;
}
.sla-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(200px, 1fr));
  gap: 10px;
}
.sla-card {
  border: 1px solid #ebeef5;
  border-radius: 6px;
  padding: 10px;
  background: #fafafa;
}
.sla-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 6px;
}
.sla-type {
  font-weight: 600;
  font-size: 13px;
}
.sla-detail {
  line-height: 1.6;
}
.muted {
  color: #909399;
}
.small {
  font-size: 12px;
}
@media (max-width: 1000px) {
  .layout {
    flex-direction: column;
  }
  .left {
    width: 100%;
  }
}
</style>
