<script setup lang="ts">
/**
 * AgentGraph 全链路评估看板。
 *
 * 页面定位：
 * - 在线自动评估：真实 chatWithGraph 每次执行后自动生成事件，本页面只负责查看。
 * - 离线回归评估：查看 golden case run 和失败样本。
 */
import { computed, onMounted, reactive, ref, watch } from 'vue'
import {
  listAgentEvalRunResults,
  listAgentEvalRuns,
  listAgentEvalTrace,
  listOnlineEvalEvents,
} from '@/api/agentGraphEval'
import { useTenantStore } from '@/store/tenant'
import { formatDateTime } from '@/utils/format'
import type {
  AgentEvalItemResult,
  AgentEvalRun,
  AgentEvalTraceEvent,
  AgentOnlineEvalEvent,
  JsonRecord,
} from '@/types/eval'

const tenantStore = useTenantStore()

const onlineLoading = ref(false)
const runLoading = ref(false)
const resultLoading = ref(false)
const traceLoading = ref(false)

const onlineEvents = ref<AgentOnlineEvalEvent[]>([])
const evalRuns = ref<AgentEvalRun[]>([])
const runResults = ref<AgentEvalItemResult[]>([])
const traceEvents = ref<AgentEvalTraceEvent[]>([])

const activeTab = ref<'online' | 'runs'>('online')
const selectedRunId = ref<number | null>(null)
const selectedResult = ref<AgentEvalItemResult | null>(null)
const detailVisible = ref(false)
const detailTitle = ref('')
const detailJson = ref('')

const filters = reactive({
  onlineLimit: 100,
  autoPassed: '' as '' | 'true' | 'false',
  runLimit: 20,
  resultLimit: 100,
})

const onlineStats = computed(() => {
  const total = onlineEvents.value.length
  const failed = onlineEvents.value.filter((item) => !item.autoPassed).length
  const passed = total - failed
  const avgScore = total === 0
    ? 0
    : onlineEvents.value.reduce((sum, item) => sum + Number(item.autoScore || 0), 0) / total
  const avgLatency = total === 0
    ? 0
    : onlineEvents.value.reduce((sum, item) => sum + Number(item.latencyMs || 0), 0) / total
  const avgTokens = total === 0
    ? 0
    : onlineEvents.value.reduce((sum, item) => sum + Number(item.estimatedTotalTokens || 0), 0) / total
  const avgCost = total === 0
    ? 0
    : onlineEvents.value.reduce((sum, item) => sum + Number(item.estimatedCostCny || 0), 0) / total
  return {
    total,
    passed,
    failed,
    passRate: total === 0 ? 0 : Math.round((passed / total) * 100),
    avgScore,
    avgLatency: Math.round(avgLatency),
    avgTokens: Math.round(avgTokens),
    avgCost,
  }
})

const runStats = computed(() => {
  const total = evalRuns.value.length
  const done = evalRuns.value.filter((item) => item.runStatus === 'DONE').length
  const failed = evalRuns.value.filter((item) => item.runStatus === 'FAILED').length
  return { total, done, failed }
})

async function loadOnlineEvents(): Promise<void> {
  if (tenantStore.currentTenantId == null) return
  onlineLoading.value = true
  try {
    onlineEvents.value = await listOnlineEvalEvents({
      tenantId: tenantStore.currentTenantId,
      limit: filters.onlineLimit,
      autoPassed: filters.autoPassed === '' ? undefined : filters.autoPassed === 'true',
    })
  } finally {
    onlineLoading.value = false
  }
}

async function loadRuns(): Promise<void> {
  if (tenantStore.currentTenantId == null) return
  runLoading.value = true
  try {
    evalRuns.value = await listAgentEvalRuns({
      tenantId: tenantStore.currentTenantId,
      limit: filters.runLimit,
    })
  } finally {
    runLoading.value = false
  }
}

async function loadRunResults(run: AgentEvalRun): Promise<void> {
  if (tenantStore.currentTenantId == null) return
  selectedRunId.value = run.id
  selectedResult.value = null
  traceEvents.value = []
  resultLoading.value = true
  try {
    runResults.value = await listAgentEvalRunResults(run.id, {
      tenantId: tenantStore.currentTenantId,
      limit: filters.resultLimit,
    })
  } finally {
    resultLoading.value = false
  }
}

async function loadTrace(result: AgentEvalItemResult): Promise<void> {
  if (tenantStore.currentTenantId == null) return
  selectedResult.value = result
  traceLoading.value = true
  try {
    traceEvents.value = await listAgentEvalTrace(result.id, tenantStore.currentTenantId)
  } finally {
    traceLoading.value = false
  }
}

function parseJson(value: string | null): unknown {
  if (!value) return null
  try {
    return JSON.parse(value)
  } catch {
    return value
  }
}

function prettyJson(value: unknown): string {
  if (typeof value === 'string') {
    const parsed = parseJson(value)
    return typeof parsed === 'string' ? parsed : JSON.stringify(parsed, null, 2)
  }
  return JSON.stringify(value, null, 2)
}

function openJson(title: string, value: unknown): void {
  detailTitle.value = title
  detailJson.value = prettyJson(value)
  detailVisible.value = true
}

function findingsCount(value: string | null): number {
  const parsed = parseJson(value)
  return Array.isArray(parsed) ? parsed.length : 0
}

function signalText(value: string | null): string {
  const parsed = parseJson(value) as JsonRecord | null
  if (!parsed || typeof parsed !== 'object') return '—'
  const active = Object.entries(parsed)
    .filter(([, v]) => v === true || (typeof v === 'number' && v > 0))
    .map(([k, v]) => (typeof v === 'number' ? `${k}:${v}` : k))
  return active.length === 0 ? '正常' : active.join(' / ')
}

function statusType(status: string | null): 'success' | 'warning' | 'danger' | 'info' {
  if (status === 'DONE') return 'success'
  if (status === 'BLOCKED_ON_CONFIRM' || status === 'RUNNING') return 'warning'
  if (status === 'FAILED') return 'danger'
  return 'info'
}

function riskType(risk: string | null): 'success' | 'warning' | 'danger' | 'info' {
  if (risk === 'HIGH' || risk === 'CRITICAL') return 'danger'
  if (risk === 'MEDIUM') return 'warning'
  if (risk === 'LOW' || risk === 'NONE') return 'success'
  return 'info'
}

watch(
  () => tenantStore.currentTenantId,
  () => {
    selectedRunId.value = null
    selectedResult.value = null
    runResults.value = []
    traceEvents.value = []
    loadOnlineEvents()
    loadRuns()
  },
)

onMounted(() => {
  loadOnlineEvents()
  loadRuns()
})
</script>

<template>
  <div class="page-container agent-eval">
    <div class="header-row">
      <div>
        <h2>链路评估</h2>
        <div class="sub-title">自动观测真实 AgentGraph 流量，并查看离线回归评估结果</div>
      </div>
      <div class="header-actions">
        <el-button @click="loadOnlineEvents">
          <el-icon><Refresh /></el-icon><span>刷新在线事件</span>
        </el-button>
        <el-button @click="loadRuns">
          <el-icon><RefreshRight /></el-icon><span>刷新回归 Run</span>
        </el-button>
      </div>
    </div>

    <div class="metric-grid">
      <div class="metric cs-card">
        <div class="metric-label">在线事件</div>
        <div class="metric-value">{{ onlineStats.total }}</div>
        <div class="metric-desc">最近 {{ filters.onlineLimit }} 条</div>
      </div>
      <div class="metric cs-card">
        <div class="metric-label">自动通过率</div>
        <div class="metric-value">{{ onlineStats.passRate }}%</div>
        <div class="metric-desc">{{ onlineStats.passed }} 通过 / {{ onlineStats.failed }} 异常</div>
      </div>
      <div class="metric cs-card">
        <div class="metric-label">平均自动分</div>
        <div class="metric-value">{{ onlineStats.avgScore.toFixed(3) }}</div>
        <div class="metric-desc">规则信号自动计算</div>
      </div>
      <div class="metric cs-card">
        <div class="metric-label">平均耗时</div>
        <div class="metric-value">{{ onlineStats.avgLatency }}ms</div>
        <div class="metric-desc">chatWithGraph 总耗时</div>
      </div>
      <div class="metric cs-card">
        <div class="metric-label">平均 Token</div>
        <div class="metric-value">{{ onlineStats.avgTokens }}</div>
        <div class="metric-desc">按中英文字符估算</div>
      </div>
      <div class="metric cs-card">
        <div class="metric-label">平均成本</div>
        <div class="metric-value">¥{{ onlineStats.avgCost.toFixed(6) }}</div>
        <div class="metric-desc">估算值，非财务结算</div>
      </div>
      <div class="metric cs-card">
        <div class="metric-label">离线 Run</div>
        <div class="metric-value">{{ runStats.total }}</div>
        <div class="metric-desc">{{ runStats.done }} 完成 / {{ runStats.failed }} 失败</div>
      </div>
    </div>

    <el-tabs v-model="activeTab" class="main-tabs">
      <el-tab-pane label="在线自动评估" name="online">
        <div class="cs-card panel">
          <div class="panel-toolbar">
            <div class="toolbar-group">
              <span class="label">状态</span>
              <el-select v-model="filters.autoPassed" size="small" style="width: 160px" @change="loadOnlineEvents">
                <el-option label="全部" value="" />
                <el-option label="仅通过" value="true" />
                <el-option label="仅异常" value="false" />
              </el-select>
              <span class="label">数量</span>
              <el-input-number v-model="filters.onlineLimit" size="small" :min="20" :max="500" :step="20" @change="loadOnlineEvents" />
            </div>
          </div>

          <el-table v-loading="onlineLoading" :data="onlineEvents" height="560" class="dense-table">
            <el-table-column prop="id" label="ID" width="80" fixed />
            <el-table-column label="结果" width="92">
              <template #default="{ row }">
                <el-tag :type="row.autoPassed ? 'success' : 'danger'" size="small">
                  {{ row.autoPassed ? '通过' : '异常' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="150">
              <template #default="{ row }">
                <el-tag :type="statusType(row.graphStatus)" size="small" effect="plain">
                  {{ row.graphStatus || '—' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="intentCode" label="意图" min-width="150" show-overflow-tooltip />
            <el-table-column label="风险" width="110">
              <template #default="{ row }">
                <el-tag :type="riskType(row.riskLevel)" size="small" effect="plain">
                  {{ row.riskLevel || '—' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="toolCount" label="工具" width="80" />
            <el-table-column prop="pendingActionCount" label="审批动作" width="100" />
            <el-table-column prop="traceNodeCount" label="节点" width="80" />
            <el-table-column label="Memory" min-width="150">
              <template #default="{ row }">
                <span>{{ row.memoryLoaded ? '已加载' : '空' }}</span>
                <span class="muted"> / 槽 {{ row.memorySlotCount ?? 0 }} / 召回 {{ row.memoryRelatedCount ?? 0 }}</span>
              </template>
            </el-table-column>
            <el-table-column label="Rewrite" min-width="150">
              <template #default="{ row }">
                <span>{{ row.rewriteStrategy || '—' }}</span>
                <span class="muted"> / {{ row.rewriteEffective ? '生效' : '透传' }}</span>
                <span class="muted"> / {{ row.rewriteLatencyMs ?? 0 }}ms</span>
              </template>
            </el-table-column>
            <el-table-column label="RAG" min-width="150">
              <template #default="{ row }">
                <span>{{ row.ragHitStatus || '—' }}</span>
                <span class="muted"> / 引用 {{ row.ragCitationCount ?? 0 }}</span>
              </template>
            </el-table-column>
            <el-table-column label="分数" width="90">
              <template #default="{ row }">{{ Number(row.autoScore || 0).toFixed(3) }}</template>
            </el-table-column>
            <el-table-column label="信号" min-width="260" show-overflow-tooltip>
              <template #default="{ row }">{{ signalText(row.signalsJson) }}</template>
            </el-table-column>
            <el-table-column label="问题数" width="90">
              <template #default="{ row }">
                <el-tag :type="findingsCount(row.findingsJson) > 0 ? 'danger' : 'success'" size="small" effect="plain">
                  {{ findingsCount(row.findingsJson) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="耗时" width="100">
              <template #default="{ row }">{{ row.latencyMs ?? '—' }}ms</template>
            </el-table-column>
            <el-table-column label="Token/成本" min-width="140">
              <template #default="{ row }">
                <span>{{ row.estimatedTotalTokens ?? 0 }}</span>
                <span class="muted"> / ¥{{ Number(row.estimatedCostCny || 0).toFixed(6) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="时间" min-width="170">
              <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="160" fixed="right">
              <template #default="{ row }">
                <el-button size="small" text type="primary" @click="openJson('自动信号', row.signalsJson)">信号</el-button>
                <el-button size="small" text type="danger" @click="openJson('问题列表', row.findingsJson)">问题</el-button>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </el-tab-pane>

      <el-tab-pane label="离线回归 Run" name="runs">
        <div class="runs-layout">
          <div class="cs-card panel run-panel">
            <div class="panel-toolbar">
              <div class="toolbar-group">
                <span class="label">Run 数量</span>
                <el-input-number v-model="filters.runLimit" size="small" :min="10" :max="100" :step="10" @change="loadRuns" />
              </div>
            </div>
            <el-table v-loading="runLoading" :data="evalRuns" height="520" highlight-current-row @row-click="loadRunResults">
              <el-table-column prop="id" label="Run" width="80" />
              <el-table-column label="状态" width="100">
                <template #default="{ row }">
                  <el-tag :type="statusType(row.runStatus)" size="small">
                    {{ row.runStatus }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="runName" label="名称" min-width="180" show-overflow-tooltip />
              <el-table-column label="通过" width="100">
                <template #default="{ row }">{{ row.passedCount }}/{{ row.itemCount }}</template>
              </el-table-column>
              <el-table-column label="指标" min-width="180" show-overflow-tooltip>
                <template #default="{ row }">{{ row.overallMetricsJson || '—' }}</template>
              </el-table-column>
              <el-table-column label="创建时间" min-width="170">
                <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
              </el-table-column>
            </el-table>
          </div>

          <div class="cs-card panel result-panel">
            <div class="panel-toolbar">
              <div class="toolbar-group">
                <span class="panel-title">Run #{{ selectedRunId || '—' }} 结果</span>
                <span class="label">数量</span>
                <el-input-number v-model="filters.resultLimit" size="small" :min="20" :max="500" :step="20" />
              </div>
            </div>
            <el-empty v-if="!selectedRunId" description="选择左侧 Run 查看结果" />
            <el-table v-else v-loading="resultLoading" :data="runResults" height="520" highlight-current-row @row-click="loadTrace">
              <el-table-column prop="id" label="结果" width="80" />
              <el-table-column label="状态" width="90">
                <template #default="{ row }">
                  <el-tag :type="row.status === 'PASS' ? 'success' : row.status === 'FAIL' ? 'danger' : 'warning'" size="small">
                    {{ row.status }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="分数" width="90">
                <template #default="{ row }">{{ Number(row.score || 0).toFixed(3) }}</template>
              </el-table-column>
              <el-table-column label="问题数" width="90">
                <template #default="{ row }">{{ findingsCount(row.findingsJson) }}</template>
              </el-table-column>
              <el-table-column label="耗时" width="100">
                <template #default="{ row }">{{ row.latencyMs ?? '—' }}ms</template>
              </el-table-column>
              <el-table-column label="操作" min-width="180">
                <template #default="{ row }">
                  <el-button size="small" text type="primary" @click.stop="openJson('节点分数', row.nodeScoresJson)">分数</el-button>
                  <el-button size="small" text type="danger" @click.stop="openJson('失败原因', row.findingsJson)">原因</el-button>
                  <el-button size="small" text @click.stop="openJson('实际响应', row.actualJson)">响应</el-button>
                </template>
              </el-table-column>
            </el-table>
          </div>
        </div>

        <div class="cs-card panel trace-panel">
          <div class="panel-toolbar">
            <span class="panel-title">Trace #{{ selectedResult?.id || '—' }}</span>
          </div>
          <el-empty v-if="!selectedResult" description="选择上方结果查看节点 trace" />
          <el-table v-else v-loading="traceLoading" :data="traceEvents" height="260">
            <el-table-column prop="nodeName" label="节点" width="180" />
            <el-table-column prop="nodeStatus" label="状态" width="130" />
            <el-table-column label="摘要" min-width="360" show-overflow-tooltip>
              <template #default="{ row }">{{ row.outputSummaryJson }}</template>
            </el-table-column>
            <el-table-column label="时间" width="170">
              <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="90">
              <template #default="{ row }">
                <el-button size="small" text type="primary" @click="openJson('Trace', row.outputSummaryJson)">查看</el-button>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="detailVisible" :title="detailTitle" width="760px" class="json-dialog">
      <pre class="json-pre">{{ detailJson }}</pre>
    </el-dialog>
  </div>
</template>

<style scoped lang="scss">
.agent-eval {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.header-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;

  h2 {
    margin: 0;
    font-size: 20px;
    font-weight: 650;
  }
}

.sub-title,
.metric-desc,
.label,
.muted {
  color: #6b7280;
  font-size: 12px;
}

.header-actions,
.toolbar-group {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.metric-grid {
  display: grid;
  grid-template-columns: repeat(7, minmax(140px, 1fr));
  gap: 12px;
}

.metric {
  padding: 14px 16px;
  min-height: 92px;
}

.metric-label {
  color: #4b5563;
  font-size: 13px;
}

.metric-value {
  margin-top: 8px;
  font-size: 28px;
  line-height: 32px;
  font-weight: 700;
  color: #1f2937;
}

.main-tabs {
  min-height: 0;
}

.panel {
  padding: 12px;
}

.panel-toolbar {
  min-height: 34px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.panel-title {
  font-weight: 600;
  color: #1f2937;
}

.runs-layout {
  display: grid;
  grid-template-columns: minmax(420px, 1fr) minmax(420px, 1fr);
  gap: 12px;
}

.trace-panel {
  margin-top: 12px;
}

.json-pre {
  margin: 0;
  padding: 12px;
  background: #111827;
  color: #e5e7eb;
  border-radius: 6px;
  max-height: 560px;
  overflow: auto;
  font-size: 12px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-word;
}

@media (max-width: 1200px) {
  .metric-grid {
    grid-template-columns: repeat(2, minmax(160px, 1fr));
  }

  .runs-layout {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 760px) {
  .header-row {
    align-items: flex-start;
    flex-direction: column;
  }

  .metric-grid {
    grid-template-columns: 1fr;
  }
}
</style>
