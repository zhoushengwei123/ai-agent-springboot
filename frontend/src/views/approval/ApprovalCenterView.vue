<script setup lang="ts">
/**
 * 待审批动作中心（阶段 5.6 Human Approval）
 * ----------------------------------------------------------------
 * 对应后端：/api/v1/cs/pending-actions/*
 *
 * 业务背景：
 *   Agent 提议的业务动作（创建售后/发券/开票）若被判为高风险（金额≥500），
 *   不会立即执行，而是落一条 pending_action 等待人工审批。
 *   本页面就是审批中心：
 *   - 低风险：用户自助 confirm（需 confirmToken）。
 *   - 高风险：主管 approve（需 supervisorId）。
 *
 * 布局：
 *   顶部：状态筛选 + 刷新 + 过期扫描按钮
 *   左：待审批动作列表（按 approvalStatus 过滤）
 *   右：选中动作详情（请求载荷 + 审计流水 + 操作按钮）
 * ----------------------------------------------------------------
 */
import { ref, reactive, watch, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import {
  listPendingActions,
  getPendingActionDetail,
  confirmPendingAction,
  approvePendingAction,
  rejectPendingAction,
  cancelPendingAction,
  expireOverdueActions,
} from '@/api/pendingAction'
import { useTenantStore } from '@/store/tenant'
import { useEnumMeta } from '@/composables/useEnumMeta'
import { formatDateTime } from '@/utils/format'
import type {
  PendingActionItem,
  PendingActionDetail,
} from '@/types/approval'
import type { ApprovalStatus } from '@/constants/enums'

const tenantStore = useTenantStore()
const {
  actionStatusTag,
  approvalStatusTag,
  actionTypeLabel,
  auditTypeLabel,
  operatorTypeLabel,
} = useEnumMeta()

/* ----------------------------- 列表 ----------------------------- */
const list = ref<PendingActionItem[]>([])
const loading = ref(false)
const statusFilter = ref<ApprovalStatus>('PENDING')
const selectedId = ref<number | null>(null)

/** 加载列表。 */
async function loadList(): Promise<void> {
  if (tenantStore.currentTenantId == null) return
  loading.value = true
  try {
    list.value = await listPendingActions(
      tenantStore.currentTenantId,
      statusFilter.value || undefined,
    )
  } finally {
    loading.value = false
  }
}

/* ----------------------------- 详情 ----------------------------- */
const detail = ref<PendingActionDetail | null>(null)
const detailLoading = ref(false)

async function onSelect(item: PendingActionItem): Promise<void> {
  selectedId.value = item.pendingActionId
  await loadDetail(item.pendingActionId)
}

async function loadDetail(id: number): Promise<void> {
  if (tenantStore.currentTenantId == null) return
  detailLoading.value = true
  try {
    detail.value = await getPendingActionDetail(id, tenantStore.currentTenantId)
  } finally {
    detailLoading.value = false
  }
}

/** 是否可操作（只有 PENDING 状态才能确认/审批/拒绝/取消）。 */
function isActionable(d: PendingActionDetail | null): boolean {
  return d?.approvalStatus === 'PENDING'
}

/* ----------------------------- 操作对话框 ----------------------------- */
type ActionType = 'confirm' | 'approve' | 'reject' | 'cancel'
const opVisible = ref(false)
const opType = ref<ActionType>('approve')
const opForm = reactive<{ supervisorId: number; operatorId: number; confirmToken: string; reason: string; comment: string }>({
  supervisorId: 1,
  operatorId: 1,
  confirmToken: '',
  reason: '',
  comment: '',
})
const submitting = ref(false)

function openOpDialog(t: ActionType): void {
  if (!isActionable(detail.value)) {
    ElMessage.warning('只有 PENDING 状态的动作才能操作')
    return
  }
  opType.value = t
  opForm.confirmToken = ''
  opForm.reason = ''
  opForm.comment = ''
  opVisible.value = true
}

/** 提交操作。 */
async function onSubmitOp(): Promise<void> {
  if (!detail.value || tenantStore.currentTenantId == null) return
  const id = detail.value.pendingActionId
  const tenantId = tenantStore.currentTenantId

  // 校验必填。
  if (opType.value === 'reject' && !opForm.reason.trim()) {
    ElMessage.warning('请填写拒绝原因')
    return
  }

  submitting.value = true
  try {
    let res
    switch (opType.value) {
      case 'confirm':
        if (!opForm.confirmToken.trim()) {
          ElMessage.warning('请填写 confirmToken')
          submitting.value = false
          return
        }
        res = await confirmPendingAction(id, {
          tenantId,
          confirmToken: opForm.confirmToken,
          operatorId: opForm.operatorId,
        })
        break
      case 'approve':
        res = await approvePendingAction(id, {
          tenantId,
          supervisorId: opForm.supervisorId,
          comment: opForm.comment,
        })
        break
      case 'reject':
        res = await rejectPendingAction(id, {
          tenantId,
          operatorId: opForm.operatorId,
          reason: opForm.reason,
        })
        break
      case 'cancel':
        res = await cancelPendingAction(id, {
          tenantId,
          operatorId: opForm.operatorId,
          reason: opForm.reason,
        })
        break
    }
    ElMessage.success(`操作完成：${res.actionStatus}`)
    opVisible.value = false
    // 刷新详情和列表。
    await loadDetail(id)
    await loadList()
  } finally {
    submitting.value = false
  }
}

/** 批量过期扫描。 */
async function onExpireScan(): Promise<void> {
  if (tenantStore.currentTenantId == null) return
  try {
    const res = await expireOverdueActions(tenantStore.currentTenantId)
    ElMessage.success(`已标记 ${res.expiredCount} 条过期`)
    await loadList()
  } catch {
    // 错误已由拦截器提示
  }
}

function onFilterChange(): void {
  selectedId.value = null
  detail.value = null
  loadList()
}

watch(
  () => tenantStore.currentTenantId,
  () => {
    selectedId.value = null
    detail.value = null
    loadList()
  },
)

onMounted(loadList)

// 把 requestPayload 格式化成可读 JSON 字符串。
function formatPayload(p: Record<string, unknown> | null): string {
  if (!p) return '—'
  return JSON.stringify(p, null, 2)
}
</script>

<template>
  <div class="page-container approval-center">
    <div class="layout">
      <!-- 左：列表 -->
      <div class="left cs-card">
        <div class="card-head">
          <span class="title">动作列表</span>
          <el-button size="small" @click="onExpireScan">
            <el-icon><Clock /></el-icon><span>过期扫描</span>
          </el-button>
        </div>
        <div class="filter-bar">
          <el-select v-model="statusFilter" size="small" @change="onFilterChange">
            <el-option label="待处理 (PENDING)" value="PENDING" />
            <el-option label="已批准 (APPROVED)" value="APPROVED" />
            <el-option label="已拒绝 (REJECTED)" value="REJECTED" />
            <el-option label="已过期 (EXPIRED)" value="EXPIRED" />
            <el-option label="已取消 (CANCELLED)" value="CANCELLED" />
            <el-option label="全部" value="" />
          </el-select>
        </div>
        <div v-loading="loading" class="list-body">
          <el-empty v-if="!loading && list.length === 0" description="暂无待审批动作" />
          <div
            v-for="item in list"
            :key="item.pendingActionId"
            :class="['pa-item', { active: selectedId === item.pendingActionId, risk: item.riskLevel === 'HIGH' || item.riskLevel === 'CRITICAL' }]"
            @click="onSelect(item)"
          >
            <div class="p-top">
              <span class="p-no text-ellipsis">{{ item.actionNo }}</span>
              <el-tag size="small" :type="approvalStatusTag(item.approvalStatus).tagType">
                {{ approvalStatusTag(item.approvalStatus).label }}
              </el-tag>
            </div>
            <div class="p-type">{{ actionTypeLabel(item.actionType) }}</div>
            <div class="p-badges">
              <el-tag size="small" :type="actionStatusTag(item.actionStatus).tagType" effect="plain">
                {{ actionStatusTag(item.actionStatus).label }}
              </el-tag>
              <el-tag
                v-if="item.requiresApproval"
                size="small"
                type="warning"
                effect="plain"
              >
                需审批
              </el-tag>
            </div>
            <div class="p-foot muted small">{{ formatDateTime(item.createdAt) }}</div>
          </div>
        </div>
      </div>

      <!-- 右：详情 -->
      <div class="right cs-card" v-loading="detailLoading">
        <el-empty v-if="!detail" description="请从左侧选择一个动作" />

        <template v-else>
          <!-- 头部 -->
          <div class="detail-head">
            <div class="head-left">
              <span class="d-no">{{ detail.actionNo }}</span>
              <el-tag size="small" :type="approvalStatusTag(detail.approvalStatus).tagType">
                {{ approvalStatusTag(detail.approvalStatus).label }}
              </el-tag>
              <el-tag size="small" :type="actionStatusTag(detail.actionStatus).tagType" effect="plain">
                {{ actionStatusTag(detail.actionStatus).label }}
              </el-tag>
            </div>
            <div class="head-right">
              <template v-if="isActionable(detail)">
                <el-button
                  v-if="!detail.requiresApproval"
                  size="small"
                  type="primary"
                  @click="openOpDialog('confirm')"
                >
                  用户确认
                </el-button>
                <el-button size="small" type="success" @click="openOpDialog('approve')">
                  主管审批
                </el-button>
                <el-button size="small" type="danger" @click="openOpDialog('reject')">
                  拒绝
                </el-button>
                <el-button size="small" @click="openOpDialog('cancel')">取消</el-button>
              </template>
            </div>
          </div>

          <!-- 基本信息 -->
          <el-descriptions :column="2" border size="small" class="info-desc">
            <el-descriptions-item label="动作类型">
              {{ actionTypeLabel(detail.actionType) }}
            </el-descriptions-item>
            <el-descriptions-item label="风险等级">
              <el-tag size="small" :type="detail.riskLevel === 'HIGH' || detail.riskLevel === 'CRITICAL' ? 'danger' : 'info'">
                {{ detail.riskLevel }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="是否需审批">
              {{ detail.requiresApproval ? '是（高风险）' : '否（低风险）' }}
            </el-descriptions-item>
            <el-descriptions-item label="审批原因">
              {{ detail.approvalReason || '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="关联会话">
              {{ detail.conversationId ?? '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="关联工单">
              {{ detail.ticketId ?? '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="过期时间">
              {{ formatDateTime(detail.expiresAt) }}
            </el-descriptions-item>
            <el-descriptions-item label="创建时间">
              {{ formatDateTime(detail.createdAt) }}
            </el-descriptions-item>
            <el-descriptions-item v-if="detail.errorMessage" label="错误信息" :span="2">
              <span class="error-text">{{ detail.errorMessage }}</span>
            </el-descriptions-item>
          </el-descriptions>

          <!-- 请求载荷 -->
          <div class="section">
            <div class="section-title">请求载荷（Agent 提议的动作参数）</div>
            <pre class="payload-box">{{ formatPayload(detail.requestPayload) }}</pre>
          </div>

          <!-- 响应载荷（执行后才有）-->
          <div v-if="detail.responsePayload" class="section">
            <div class="section-title">执行结果</div>
            <pre class="payload-box success">{{ formatPayload(detail.responsePayload) }}</pre>
          </div>

          <!-- 审计流水 -->
          <div class="section">
            <div class="section-title">审计流水（{{ detail.audits.length }}）</div>
            <el-empty v-if="detail.audits.length === 0" description="暂无审计" :image-size="40" />
            <div v-else class="audit-list">
              <div v-for="(a, idx) in detail.audits" :key="idx" class="audit-item">
                <div class="audit-dot" />
                <div class="audit-content">
                  <div class="audit-line">
                    <strong>{{ auditTypeLabel(a.auditType) }}</strong>
                    <span class="small muted">
                      {{ operatorTypeLabel(a.operatorType) }}
                      <template v-if="a.operatorId">#{{ a.operatorId }}</template>
                    </span>
                  </div>
                  <div v-if="a.auditSummary" class="audit-summary small">
                    {{ a.auditSummary }}
                  </div>
                  <div class="audit-time small muted">{{ formatDateTime(a.createdAt) }}</div>
                </div>
              </div>
            </div>
          </div>
        </template>
      </div>
    </div>

    <!-- 操作对话框 -->
    <el-dialog
      v-model="opVisible"
      :title="{ confirm: '用户确认', approve: '主管审批', reject: '拒绝动作', cancel: '取消动作' }[opType]"
      width="460px"
    >
      <el-form label-width="100px">
        <template v-if="opType === 'confirm'">
          <el-form-item label="confirmToken" required>
            <el-input
              v-model="opForm.confirmToken"
              placeholder="创建动作时返回的防重放令牌"
            />
          </el-form-item>
          <el-form-item label="操作人 ID">
            <el-input-number v-model="opForm.operatorId" :min="1" />
          </el-form-item>
        </template>
        <template v-else-if="opType === 'approve'">
          <el-form-item label="主管 ID" required>
            <el-input-number v-model="opForm.supervisorId" :min="1" />
          </el-form-item>
          <el-form-item label="审批意见">
            <el-input v-model="opForm.comment" type="textarea" :rows="2" />
          </el-form-item>
        </template>
        <template v-else>
          <el-form-item label="操作人 ID">
            <el-input-number v-model="opForm.operatorId" :min="1" />
          </el-form-item>
          <el-form-item v-if="opType === 'reject'" label="拒绝原因" required>
            <el-input v-model="opForm.reason" type="textarea" :rows="2" />
          </el-form-item>
          <el-form-item v-else label="取消原因">
            <el-input v-model="opForm.reason" type="textarea" :rows="2" />
          </el-form-item>
        </template>
      </el-form>
      <template #footer>
        <el-button @click="opVisible = false">取消</el-button>
        <el-button
          :type="opType === 'approve' ? 'success' : opType === 'reject' ? 'danger' : 'primary'"
          :loading="submitting"
          @click="onSubmitOp"
        >
          确认提交
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped lang="scss">
.approval-center {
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
.pa-item {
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
  &.risk {
    background: #fef0f0;
    &:hover {
      background: #fde2e2;
    }
    &.active {
      background: #fde2e2;
      border-left-color: #f56c6c;
    }
  }
}
.p-top {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 6px;
  margin-bottom: 4px;
}
.p-no {
  font-weight: 600;
  font-size: 13px;
}
.p-type {
  font-size: 13px;
  color: #303133;
  margin-bottom: 6px;
}
.p-badges {
  display: flex;
  gap: 4px;
  margin-bottom: 4px;
}
.p-foot {
  font-size: 11px;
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
  margin-bottom: 14px;
  flex-wrap: wrap;
  gap: 8px;
}
.head-left {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.d-no {
  font-weight: 700;
  font-size: 16px;
}
.info-desc {
  margin-bottom: 16px;
}
.error-text {
  color: #f56c6c;
}
.section {
  margin-bottom: 20px;
}
.section-title {
  font-weight: 600;
  font-size: 13px;
  color: #606266;
  margin-bottom: 8px;
  padding-bottom: 6px;
  border-bottom: 1px solid #f5f5f5;
}
.payload-box {
  background: #f5f7fa;
  padding: 12px;
  border-radius: 6px;
  font-size: 12px;
  line-height: 1.6;
  overflow-x: auto;
  margin: 0;
  font-family: 'Consolas', 'Monaco', monospace;
  &.success {
    background: #f0f9eb;
  }
}
.audit-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.audit-item {
  display: flex;
  gap: 10px;
}
.audit-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  margin-top: 6px;
  flex-shrink: 0;
  background: #409eff;
}
.audit-content {
  flex: 1;
  min-width: 0;
}
.audit-line {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 2px;
}
.audit-summary {
  color: #606266;
  margin-bottom: 2px;
}
.audit-time {
  font-size: 11px;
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
