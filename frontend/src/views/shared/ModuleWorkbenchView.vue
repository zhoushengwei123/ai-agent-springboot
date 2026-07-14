<script setup lang="ts">
/**
 * 后端契约未冻结模块的可交互工作台原型。
 * 不在十几个页面中复制相同的搜索、分页、状态和空态代码；路由通过 moduleKey
 * 注入领域文案与样例数据。正式联调时按领域拆分 API/store，但共享表格骨架仍保留。
 */
import { computed, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'

type Row = { id: string; name: string; scope: string; status: string; owner: string; updatedAt: string }
const route = useRoute()
const keyword = ref('')
const status = ref('')
const dialogVisible = ref(false)

const configs: Record<string, { eyebrow: string; title: string; description: string; primary: string; metrics: Array<[string,string,string]>; rows: Row[] }> = {
  orders: { eyebrow:'乘客服务', title:'我的订单', description:'查看行程与高风险动作处理进度', primary:'查询订单', metrics:[['进行中','1','等待出行'],['待审批','1','退款申请'],['近 30 天','8','全部订单']], rows:[{id:'A202607120086',name:'北京南站 → 首都机场 T3',scope:'本人订单 · ¥70.00',status:'进行中',owner:'乘客本人',updatedAt:'今天 14:30'},{id:'A202607080112',name:'望京 SOHO → 北京西站',scope:'退款 ¥58.00',status:'等待审批',owner:'乘客本人',updatedAt:'07-08 18:20'}] },
  memories: { eyebrow:'隐私中心', title:'长期记忆管理', description:'控制 Agent 可用于个性化服务的信息', primary:'管理授权', metrics:[['有效记忆','6','已获同意'],['待确认','1','来源需确认'],['已删除','3','近 30 天']], rows:[{id:'MEM-0091',name:'偏好使用后排安静车型',scope:'出行偏好 · 用户明确提供',status:'有效',owner:'仅本人可见',updatedAt:'07-10 09:20'},{id:'MEM-0088',name:'常用出发地：北京南站',scope:'位置偏好 · 对话归纳',status:'待确认',owner:'仅本人可见',updatedAt:'07-08 15:12'}] },
  users: { eyebrow:'身份与权限', title:'用户管理', description:'管理账号、MFA、角色与会话撤销', primary:'邀请用户', metrics:[['活跃用户','1,286','近 30 天'],['MFA 覆盖','96.8%','管理账号'],['禁用账号','12','风险处置']], rows:[{id:'U-10086',name:'王敏',scope:'北京客服一部',status:'正常',owner:'customer_service',updatedAt:'10 分钟前'},{id:'U-10072',name:'赵磊',scope:'租户运营中心',status:'正常',owner:'service_supervisor',updatedAt:'1 小时前'}] },
  roles: { eyebrow:'身份与权限', title:'角色与数据范围', description:'统一管理 API、Tool、知识库和审批权限', primary:'新建角色', metrics:[['系统角色','8','不可删除'],['自定义角色','5','当前租户'],['高风险权限','12','需二次确认']], rows:[{id:'ROLE-08',name:'客服专员',scope:'所属部门 / 城市',status:'已发布',owner:'18 项权限',updatedAt:'07-11 16:30'},{id:'ROLE-11',name:'政策审核员',scope:'授权知识库',status:'草稿',owner:'7 项权限',updatedAt:'07-10 11:02'}] },
  departments: { eyebrow:'组织管理', title:'部门与数据范围', description:'维护运营公司、部门和城市层级', primary:'新建部门', metrics:[['运营主体','3','当前租户'],['业务部门','18','已启用'],['覆盖城市','42','数据范围']], rows:[{id:'DEP-1101',name:'北京客服中心',scope:'北京市 110000',status:'启用',owner:'186 人',updatedAt:'07-09 12:22'},{id:'DEP-3101',name:'上海客服中心',scope:'上海市 310000',status:'启用',owner:'142 人',updatedAt:'07-08 17:06'}] },
  scenes: { eyebrow:'Agent 控制面', title:'业务场景', description:'以受控 Workflow 组合 Agent、知识库和 Tool', primary:'新建场景', metrics:[['已发布','6','生产可用'],['审核中','2','等待审批'],['草稿','4','未生效']], rows:[{id:'SCN-TRAVEL-01',name:'交通政策问答',scope:'GLM-4.5 · 政策知识库',status:'已发布',owner:'v12',updatedAt:'07-12 09:40'},{id:'SCN-ORDER-02',name:'订单退款与改签',scope:'订单 Tool · 人工审批',status:'审核中',owner:'v7',updatedAt:'07-11 18:12'}] },
  agents: { eyebrow:'Agent 控制面', title:'Agent 编排', description:'配置 Supervisor 与领域 Worker 的协作边界', primary:'注册 Agent', metrics:[['在线 Agent','9','生产版本'],['Worker','7','专业节点'],['异常路由','0.18%','近 24h']], rows:[{id:'AGT-SUP-01',name:'Travel Supervisor',scope:'意图路由 / 预算分配',status:'运行中',owner:'GLM-4.5',updatedAt:'07-12 08:10'},{id:'AGT-ORDER-03',name:'Order Worker',scope:'订单查询 / 动作草案',status:'运行中',owner:'Qwen 27B',updatedAt:'07-11 20:42'}] },
  prompts: { eyebrow:'Agent 控制面', title:'Prompt 版本', description:'审阅变量、Diff、灰度与回滚记录', primary:'新建版本', metrics:[['生产版本','18','已冻结'],['待审核','3','禁止发布'],['本月回滚','1','已审计']], rows:[{id:'PRM-208',name:'交通政策回答模板',scope:'变量 8 · 测试 24/24',status:'生产中',owner:'v18',updatedAt:'07-12 08:56'},{id:'PRM-211',name:'退款解释模板',scope:'变量 12 · 测试 18/20',status:'审核中',owner:'v7',updatedAt:'07-11 19:22'}] },
  tools: { eyebrow:'Agent 控制面', title:'Tool 注册中心', description:'管理风险、权限、超时与审批策略', primary:'同步注册表', metrics:[['已注册','16','后端提供'],['高风险','5','必须审批'],['熔断','1','自动降级']], rows:[{id:'TOOL-ORDER-01',name:'get_order',scope:'READ · 3000ms',status:'可用',owner:'order.read',updatedAt:'刚刚'},{id:'TOOL-REFUND-03',name:'refund_order',scope:'HIGH / WRITE · 不重试',status:'受控',owner:'order.refund',updatedAt:'5 分钟前'}] },
  knowledge: { eyebrow:'RAG 治理', title:'知识库', description:'管理文档 ACL、版本、OCR 与索引发布', primary:'新建知识库', metrics:[['知识库','12','当前租户'],['有效文档','8,642','已发布'],['处理任务','7','OCR / 索引']], rows:[{id:'KB-POLICY-01',name:'交通政策知识库',scope:'机密 · 北京市',status:'已发布',owner:'2,462 文档',updatedAt:'07-12 09:15'},{id:'KB-OPS-04',name:'客服操作手册',scope:'内部 · 客服角色',status:'构建中',owner:'816 文档',updatedAt:'07-12 08:40'}] },
  ragJobs: { eyebrow:'RAG 治理', title:'文档与索引任务', description:'跟踪验证、OCR、切片、Embedding 与发布', primary:'上传文档', metrics:[['处理中','7','实时更新'],['低置信度','3','需人工复核'],['今日完成','126','成功率 98.4%']], rows:[{id:'JOB-260712-88',name:'北京市网约车管理办法.pdf',scope:'OCR 98% · 42 页',status:'索引中',owner:'交通政策库',updatedAt:'1 分钟前'},{id:'JOB-260712-71',name:'机场接驳表.xlsx',scope:'表格解析 · 16 Sheet',status:'待复核',owner:'运营知识库',updatedAt:'18 分钟前'}] },
  token: { eyebrow:'成本治理', title:'Token 与预算', description:'监控模型、租户和场景用量及应急额度', primary:'预算策略', metrics:[['今日用量','1.21 亿','软上限 60.5%'],['预估成本','¥18,642','较昨日 +8.2%'],['应急额度','未启用','最大额外 20%']], rows:[{id:'BUDGET-GLM',name:'GLM-4.5 主模型',scope:'交通问答 / 订单场景',status:'正常',owner:'8,320 万 Token',updatedAt:'实时'},{id:'BUDGET-QWEN',name:'Qwen 27B 备用模型',scope:'降级与批量任务',status:'正常',owner:'1,920 万 Token',updatedAt:'实时'}] },
  audit: { eyebrow:'安全治理', title:'审计事件', description:'查询权限、Tool、审批、知识和发布行为', primary:'导出审计', metrics:[['今日事件','86,214','已完整入库'],['拒绝决策','1,082','默认拒绝'],['高风险事件','23','正在处理']], rows:[{id:'AUD-9F28A',name:'tool.refund_order.execute',scope:'订单 A202607120086',status:'等待审批',owner:'policy-v12.3',updatedAt:'10:42:18'},{id:'AUD-9F271',name:'knowledge.publish',scope:'交通政策库 v26',status:'允许',owner:'reviewer-021',updatedAt:'10:38:02'}] },
  health: { eyebrow:'可观测性', title:'系统健康', description:'查看 API、队列、存储和外部 Provider 状态', primary:'运行诊断', metrics:[['可用性','99.98%','近 30 天'],['告警','2','无阻断告警'],['Kafka 积压','126','低于阈值']], rows:[{id:'SVC-API',name:'Agent API',scope:'3/3 实例 · P95 84ms',status:'健康',owner:'100 RPS',updatedAt:'5 秒前'},{id:'SVC-LLM',name:'GLM Provider',scope:'P95 1.84s · 0.12% 错误',status:'观察',owner:'主模型',updatedAt:'8 秒前'}] },
}

const fallback = configs.scenes
const config = computed(() => configs[String(route.meta.moduleKey)] ?? fallback)
const filteredRows = computed(() => config.value.rows.filter((row) => (!keyword.value || `${row.id}${row.name}${row.scope}`.toLowerCase().includes(keyword.value.toLowerCase())) && (!status.value || row.status === status.value)))
const statuses = computed(() => [...new Set(config.value.rows.map((row) => row.status))])

function createItem(): void { dialogVisible.value = true }
function confirmCreate(): void { dialogVisible.value = false; ElMessage.success(`${config.value.primary}操作已记录（Mock）`) }
</script>

<template>
  <div class="module-page page-container">
    <div class="module-head"><div><p>{{ config.eyebrow }}</p><h1>{{ config.title }}</h1><span>{{ config.description }}</span></div><el-button type="primary" @click="createItem"><el-icon><Plus /></el-icon>{{ config.primary }}</el-button></div>
    <section class="module-metrics"><article v-for="metric in config.metrics" :key="metric[0]"><span>{{ metric[0] }}</span><strong>{{ metric[1] }}</strong><small>{{ metric[2] }}</small></article></section>
    <section class="data-panel">
      <div class="toolbar"><div><el-input v-model="keyword" clearable placeholder="搜索名称、编号或范围" style="width:280px"><template #prefix><el-icon><Search /></el-icon></template></el-input><el-select v-model="status" clearable placeholder="全部状态" style="width:140px"><el-option v-for="item in statuses" :key="item" :label="item" :value="item" /></el-select></div><div><el-button><el-icon><Refresh /></el-icon></el-button><el-button><el-icon><Download /></el-icon>导出</el-button></div></div>
      <el-table :data="filteredRows" row-key="id">
        <el-table-column prop="id" label="编号" width="160" /><el-table-column prop="name" label="名称 / 事件" min-width="220"><template #default="{ row }"><strong>{{ row.name }}</strong></template></el-table-column><el-table-column prop="scope" label="范围 / 配置" min-width="210" /><el-table-column label="状态" width="120"><template #default="{ row }"><el-tag :type="['正常','健康','有效','可用','允许','已发布','生产中','运行中','启用','进行中'].includes(row.status) ? 'success' : ['等待审批','审核中','待确认','待复核','观察'].includes(row.status) ? 'warning' : 'info'" effect="plain">{{ row.status }}</el-tag></template></el-table-column><el-table-column prop="owner" label="负责人 / 用量" min-width="150" /><el-table-column prop="updatedAt" label="更新时间" width="150" /><el-table-column label="操作" width="130" fixed="right"><template #default><el-button text type="primary">查看</el-button><el-dropdown><el-button text><el-icon><MoreFilled /></el-icon></el-button><template #dropdown><el-dropdown-menu><el-dropdown-item>编辑</el-dropdown-item><el-dropdown-item>查看审计</el-dropdown-item></el-dropdown-menu></template></el-dropdown></template></el-table-column>
        <template #empty><el-empty description="没有符合条件的数据" /></template>
      </el-table>
      <div class="pagination"><span>共 {{ filteredRows.length }} 条演示记录</span><el-pagination layout="prev, pager, next" :total="filteredRows.length" :page-size="10" /></div>
    </section>
    <el-dialog v-model="dialogVisible" :title="config.primary" width="520px"><el-alert title="当前页面处于 API Mock 模式，提交仅用于验收交互，不会写入生产数据。" type="info" :closable="false" /><el-form label-position="top" style="margin-top:18px"><el-form-item label="名称"><el-input placeholder="请输入名称" /></el-form-item><el-form-item label="数据范围"><el-select model-value="TENANT" style="width:100%"><el-option label="当前租户" value="TENANT" /><el-option label="指定部门" value="DEPARTMENT" /></el-select></el-form-item><el-form-item label="变更原因"><el-input type="textarea" :rows="3" placeholder="高风险配置必须填写原因" /></el-form-item></el-form><template #footer><el-button @click="dialogVisible=false">取消</el-button><el-button type="primary" @click="confirmCreate">提交</el-button></template></el-dialog>
  </div>
</template>

<style scoped lang="scss">
.module-page { padding:28px; background:#f3f7f8; color:#173240; }.module-head { display:flex; align-items:flex-end; justify-content:space-between; gap:16px; margin-bottom:22px; }.module-head p { margin:0 0 5px; color:#15a394; font-size:11px; font-weight:800; letter-spacing:.09em; }.module-head h1 { margin:0; font-size:26px; letter-spacing:-.03em; }.module-head span { display:block; margin-top:7px; color:#7b8d95; }.module-metrics { display:grid; grid-template-columns:repeat(3,1fr); gap:14px; margin-bottom:14px; }.module-metrics article { padding:18px 20px; border:1px solid #e0e9ec; border-radius:12px; background:white; }.module-metrics span { color:#71868f; font-size:11px; }.module-metrics strong { display:block; margin:7px 0 2px; font-size:23px; }.module-metrics small { color:#95a4aa; }.data-panel { padding:18px; border:1px solid #e0e9ec; border-radius:12px; background:#fff; }.toolbar { display:flex; justify-content:space-between; gap:12px; margin-bottom:16px; }.toolbar>div { display:flex; gap:8px; }.pagination { display:flex; justify-content:space-between; align-items:center; padding-top:15px; color:#91a0a6; font-size:11px; }
@media(max-width:760px){.module-page{padding:16px}.module-head{align-items:flex-start;flex-direction:column}.module-metrics{grid-template-columns:1fr}.toolbar,.toolbar>div{align-items:stretch;flex-direction:column}.toolbar :deep(.el-input),.toolbar :deep(.el-select){width:100%!important}}
</style>
