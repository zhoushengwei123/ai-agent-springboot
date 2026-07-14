<script setup lang="ts">
/** 管理端生产治理总览。当前数值为显式标记的演示快照，等待 B15 指标接口联调。 */
import { computed } from 'vue'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { LineChart, BarChart } from 'echarts/charts'
import { GridComponent, TooltipComponent } from 'echarts/components'

use([CanvasRenderer, LineChart, BarChart, GridComponent, TooltipComponent])
const trafficOption = computed(() => ({
  color: ['#18a999', '#ffb547'],
  tooltip: { trigger: 'axis' },
  grid: { top: 20, left: 30, right: 16, bottom: 24 },
  xAxis: { type: 'category', boundaryGap: false, data: ['00:00','04:00','08:00','12:00','16:00','20:00','24:00'], axisLine: { lineStyle: { color: '#d8e2e6' } } },
  yAxis: { type: 'value', splitLine: { lineStyle: { color: '#edf2f4' } } },
  series: [
    { type: 'line', smooth: true, symbol: 'none', areaStyle: { opacity: .1 }, data: [22,18,54,82,66,91,58] },
    { type: 'line', smooth: true, symbol: 'none', data: [8,6,16,27,20,31,19] },
  ],
}))
const tokenOption = computed(() => ({
  color: ['#123d50', '#27b7a6'], tooltip: { trigger: 'axis' },
  grid: { top: 20, left: 36, right: 12, bottom: 24 },
  xAxis: { type: 'category', data: ['GLM-4.5','Qwen 27B','Embedding','Rerank'], axisLine: { lineStyle: { color: '#d8e2e6' } } },
  yAxis: { type: 'value', splitLine: { lineStyle: { color: '#edf2f4' } } },
  series: [{ type: 'bar', barWidth: 22, data: [83,19,12,7], itemStyle: { borderRadius: [5,5,0,0] } }],
}))
const health = [
  ['Agent API','99.98%','健康'], ['Kafka','积压 126','健康'], ['MySQL','12 ms','健康'],
  ['Redis','4 ms','健康'], ['Qdrant','28 ms','健康'], ['GLM Provider','P95 1.8s','观察'],
]
</script>

<template>
  <div class="admin-dashboard page-container">
    <div class="page-heading"><div><p>运营总览 · 2026-07-12</p><h1>企业智能体控制台</h1><span>掌握服务质量、预算消耗与系统运行风险</span></div><div class="heading-actions"><el-tag type="warning" effect="plain">演示数据</el-tag><el-button><el-icon><Refresh /></el-icon>刷新</el-button><el-button type="primary"><el-icon><Download /></el-icon>导出日报</el-button></div></div>
    <section class="metrics">
      <article><div class="metric-icon teal"><el-icon><ChatDotRound /></el-icon></div><div><span>今日 Agent Run</span><strong>18,642</strong><small class="up">↑ 12.8% 较昨日</small></div></article>
      <article><div class="metric-icon blue"><el-icon><Coin /></el-icon></div><div><span>今日 Token</span><strong>1.21 亿</strong><small>日软上限的 60.5%</small></div></article>
      <article><div class="metric-icon amber"><el-icon><Timer /></el-icon></div><div><span>P95 首 Token</span><strong>1.84 s</strong><small class="up">目标 &lt; 2.0 s</small></div></article>
      <article><div class="metric-icon red"><el-icon><Warning /></el-icon></div><div><span>待处理审批</span><strong>23</strong><small class="warn">5 项将在 30 分钟内过期</small></div></article>
    </section>
    <section class="dashboard-grid">
      <article class="panel span-2"><div class="panel-head"><div><h3>实时请求趋势</h3><p>Agent Run / 分钟 · 最近 24 小时</p></div><div class="legend"><span><i class="teal-dot"/>成功</span><span><i class="amber-dot"/>降级</span></div></div><v-chart class="chart" :option="trafficOption" autoresize /></article>
      <article class="panel budget"><div class="panel-head"><div><h3>Token 预算水位</h3><p>每日硬上限 2.4 亿</p></div><el-button text>查看详情</el-button></div><div class="gauge"><div class="gauge-value"><strong>50.4%</strong><span>已使用</span></div></div><div class="budget-row"><span>1.21 亿 / 2.4 亿</span><b>剩余 1.19 亿</b></div><div class="thresholds"><i/><i/><i/><i/><i/></div><div class="threshold-labels"><span>1.4亿</span><span>1.7亿</span><span>2亿</span><span>2.2亿</span><span>2.4亿</span></div></article>
      <article class="panel span-2"><div class="panel-head"><div><h3>模型用量分布</h3><p>单位：百万 Token</p></div><el-select model-value="today" size="small" style="width:100px"><el-option label="今日" value="today" /></el-select></div><v-chart class="chart small-chart" :option="tokenOption" autoresize /></article>
      <article class="panel"><div class="panel-head"><div><h3>核心依赖健康</h3><p>最近 5 分钟探测结果</p></div><span class="live"><i/>实时</span></div><div class="health-list"><div v-for="item in health" :key="item[0]"><span><i :class="item[2] === '健康' ? 'ok' : 'watch'"/>{{ item[0] }}</span><b>{{ item[1] }}</b></div></div></article>
    </section>
  </div>
</template>

<style scoped lang="scss">
.admin-dashboard { padding: 28px; color: #173240; background: #f3f7f8; }.page-heading { display:flex; justify-content:space-between; gap:20px; align-items:flex-end; margin-bottom:24px; }.page-heading p { margin:0 0 5px; color:#18a999; font-size:11px; font-weight:800; letter-spacing:.08em; }.page-heading h1 { margin:0; font-size:27px; letter-spacing:-.03em; }.page-heading span { display:block; margin-top:7px; color:#738791; }.heading-actions { display:flex; align-items:center; gap:8px; }.metrics { display:grid; grid-template-columns:repeat(4,1fr); gap:14px; margin-bottom:14px; }.metrics article { padding:19px; border:1px solid #e0e9ec; border-radius:13px; background:white; display:flex; align-items:center; gap:14px; box-shadow:0 4px 14px rgba(20,56,70,.03); }.metric-icon { width:43px; height:43px; border-radius:11px; display:grid; place-items:center; font-size:20px; }.metric-icon.teal { background:#e4f7f4; color:#129888; }.metric-icon.blue { background:#e6f0f6; color:#286785; }.metric-icon.amber { background:#fff3dc; color:#c58117; }.metric-icon.red { background:#feeceb; color:#cf514d; }.metrics span { color:#73848c; font-size:11px; }.metrics strong { display:block; margin:4px 0 2px; font-size:23px; }.metrics small { color:#899aa2; }.metrics .up { color:#158c6f; }.metrics .warn { color:#d26631; }.dashboard-grid { display:grid; grid-template-columns:2fr 1fr; gap:14px; }.panel { min-width:0; padding:20px; border:1px solid #e0e9ec; border-radius:13px; background:white; }.panel-head { display:flex; justify-content:space-between; align-items:flex-start; margin-bottom:14px; }.panel h3 { margin:0 0 5px; font-size:15px; }.panel p { margin:0; color:#86979f; font-size:11px; }.chart { height:250px; }.small-chart { height:225px; }.legend { display:flex; gap:12px; color:#70848c; font-size:11px; }.legend i,.live i { display:inline-block; width:7px; height:7px; margin-right:5px; border-radius:50%; }.teal-dot { background:#18a999; }.amber-dot { background:#ffb547; }.gauge { width:150px; height:75px; margin:26px auto 8px; border-radius:150px 150px 0 0; background:conic-gradient(from 270deg at 50% 100%, #1ba999 0 25%, #e8eff1 25% 50%, transparent 50%); position:relative; }.gauge::after { content:''; position:absolute; left:27px; right:27px; bottom:0; height:48px; border-radius:90px 90px 0 0; background:white; }.gauge-value { position:absolute; z-index:1; bottom:-4px; left:0; right:0; text-align:center; }.gauge-value strong { display:block; font-size:25px; }.gauge-value span { color:#8a9aa1; font-size:10px; }.budget-row { display:flex; justify-content:space-between; margin-top:20px; color:#71848d; font-size:11px; }.budget-row b { color:#173240; }.thresholds { display:grid; grid-template-columns:repeat(5,1fr); gap:3px; margin-top:15px; }.thresholds i { height:7px; background:#dfe8eb; }.thresholds i:first-child,.thresholds i:nth-child(2) { background:#22ad9e; }.threshold-labels { display:flex; justify-content:space-between; color:#9aabb2; font-size:8px; margin-top:4px; }.live { color:#279c70; font-size:10px; }.live i { background:#32c98e; }.health-list { display:grid; gap:3px; }.health-list div { display:flex; justify-content:space-between; align-items:center; padding:9px 0; border-bottom:1px solid #edf2f3; font-size:11px; }.health-list span { display:flex; align-items:center; gap:7px; }.health-list i { width:7px; height:7px; border-radius:50%; }.health-list .ok { background:#31bf86; }.health-list .watch { background:#f2a93b; }.health-list b { font-weight:600; color:#657a84; }
@media(max-width:1100px){.metrics{grid-template-columns:repeat(2,1fr)}.dashboard-grid{grid-template-columns:1fr}.span-2{grid-column:auto}}@media(max-width:680px){.admin-dashboard{padding:16px}.page-heading{align-items:flex-start;flex-direction:column}.heading-actions{flex-wrap:wrap}.metrics{grid-template-columns:1fr}}
</style>
