<script setup lang="ts">
/**
 * 总览看板
 * ----------------------------------------------------------------
 * 当前阶段定位：验证 ECharts 链路可用 + 展示当前租户的会话分类统计。
 *
 * 数据来源：拉取当前租户前 200 条会话，在前端按状态/风险/意图聚合统计。
 * （后端暂无专门的统计接口，这里用分页拉取 + 前端聚合的方式做近似展示，
 *  真实生产会换成后端聚合接口，这里为阶段13质检指标预留图表组件。）
 *
 * 三个图表：
 *   - 会话状态分布（饼图）
 *   - 风险等级分布（柱状图）
 *   - 意图分类分布（横向柱状图）
 * ----------------------------------------------------------------
 */
import { ref, computed, watch, onMounted } from 'vue'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { PieChart, BarChart } from 'echarts/charts'
import {
  TitleComponent,
  TooltipComponent,
  LegendComponent,
  GridComponent,
} from 'echarts/components'
import { pageConversations } from '@/api/foundation'
import { useTenantStore } from '@/store/tenant'
import { useEnumMeta } from '@/composables/useEnumMeta'
import type { CsConversation } from '@/types/foundation'
import {
  CONVERSATION_STATUS_META,
  RISK_META,
  INTENT_META,
  type ConversationStatus,
  type RiskLevel,
  type IntentCode,
} from '@/constants/enums'

// 按需注册 ECharts 模块（减小打包体积）。
use([
  CanvasRenderer,
  PieChart,
  BarChart,
  TitleComponent,
  TooltipComponent,
  LegendComponent,
  GridComponent,
])

const tenantStore = useTenantStore()
const { conversationStatusTag, riskTag, intentTag } = useEnumMeta()

const loading = ref(false)
const conversations = ref<CsConversation[]>([])

/** 拉取当前租户的会话（取前 200 条用于聚合）。 */
async function load(): Promise<void> {
  if (tenantStore.currentTenantId == null) {
    conversations.value = []
    return
  }
  loading.value = true
  try {
    const res = await pageConversations({
      tenantId: tenantStore.currentTenantId,
      pageNo: 1,
      pageSize: 200,
    })
    conversations.value = res.records
  } finally {
    loading.value = false
  }
}

/* ----------------------------- 统计聚合 ----------------------------- */
const statusStats = computed(() => {
  const map = new Map<string, number>()
  for (const c of conversations.value) {
    map.set(c.conversationStatus, (map.get(c.conversationStatus) ?? 0) + 1)
  }
  return (Object.keys(CONVERSATION_STATUS_META) as ConversationStatus[]).map((k) => ({
    name: conversationStatusTag(k).label,
    value: map.get(k) ?? 0,
  }))
})

const riskStats = computed(() => {
  const map = new Map<string, number>()
  for (const c of conversations.value) {
    const key = c.riskLevel ?? 'NONE'
    map.set(key, (map.get(key) ?? 0) + 1)
  }
  return (Object.keys(RISK_META) as RiskLevel[]).map((k) => ({
    name: riskTag(k).label,
    value: map.get(k) ?? 0,
  }))
})

const intentStats = computed(() => {
  const map = new Map<string, number>()
  for (const c of conversations.value) {
    const key = c.currentIntent ?? 'UNKNOWN'
    map.set(key, (map.get(key) ?? 0) + 1)
  }
  // 只展示数量 > 0 的意图，按数量降序。
  return (Object.keys(INTENT_META) as IntentCode[])
    .map((k) => ({ name: intentTag(k).label, value: map.get(k) ?? 0 }))
    .filter((x) => x.value > 0)
    .sort((a, b) => b.value - a.value)
})

/* ----------------------------- ECharts 配置 ----------------------------- */
const statusOption = computed(() => ({
  tooltip: { trigger: 'item', formatter: '{b}: {c} ({d}%)' },
  legend: { bottom: 0 },
  series: [
    {
      type: 'pie',
      radius: ['40%', '70%'],
      data: statusStats.value,
    },
  ],
}))

const riskOption = computed(() => ({
  tooltip: { trigger: 'axis' },
  xAxis: {
    type: 'category',
    data: riskStats.value.map((x) => x.name),
  },
  yAxis: { type: 'value' },
  series: [{ type: 'bar', data: riskStats.value.map((x) => x.value) }],
}))

const intentOption = computed(() => ({
  tooltip: { trigger: 'axis' },
  xAxis: { type: 'value' },
  yAxis: {
    type: 'category',
    data: intentStats.value.map((x) => x.name),
  },
  series: [{ type: 'bar', data: intentStats.value.map((x) => x.value) }],
}))

watch(() => tenantStore.currentTenantId, load)
onMounted(load)
</script>

<template>
  <div class="page-container" v-loading="loading">
    <!-- 顶部摘要 -->
    <div class="summary">
      <el-card shadow="never" class="summary-card">
        <div class="num">{{ conversations.length }}</div>
        <div class="label">当前租户会话数（采样）</div>
      </el-card>
      <el-card shadow="never" class="summary-card">
        <div class="num">{{ tenantStore.currentTenant?.tenantName ?? '—' }}</div>
        <div class="label">当前租户</div>
      </el-card>
    </div>

    <!-- 图表区 -->
    <div class="charts">
      <el-card shadow="never" class="chart-card">
        <template #header>会话状态分布</template>
        <v-chart class="chart" :option="statusOption" autoresize />
      </el-card>
      <el-card shadow="never" class="chart-card">
        <template #header>风险等级分布</template>
        <v-chart class="chart" :option="riskOption" autoresize />
      </el-card>
      <el-card shadow="never" class="chart-card">
        <template #header>意图分类分布</template>
        <v-chart class="chart" :option="intentOption" autoresize />
      </el-card>
    </div>
  </div>
</template>

<style scoped lang="scss">
.summary {
  display: flex;
  gap: 12px;
  margin-bottom: 16px;
}
.summary-card {
  flex: 1;
  .num {
    font-size: 24px;
    font-weight: 700;
    color: #409eff;
  }
  .label {
    color: #909399;
    font-size: 13px;
    margin-top: 4px;
  }
}
.charts {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 12px;
}
.chart-card {
  min-width: 0;
}
.chart {
  height: 280px;
}
@media (max-width: 1100px) {
  .charts {
    grid-template-columns: 1fr;
  }
}
</style>
