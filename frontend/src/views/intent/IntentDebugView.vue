<script setup lang="ts">
/**
 * 意图识别调试台
 * ----------------------------------------------------------------
 * 对应后端阶段 2：POST /api/v1/cs/intent/analyze-text
 *
 * 用途：输入一段客户消息文本，调用规则意图识别（不落库），
 *      实时展示分类结果：意图码 / 业务类型 / 情绪 / 风险 / 路由建议 /
 *      命中关键词 / 置信度 / 可读解释。
 *
 * 这是阶段 2 规则引擎的可视化调试器，可用于：
 *   - 验证某句话会被分到哪个意图、判为什么风险。
 *   - 排查“为什么某条投诉没被判高风险”——看 matchedKeywords 是否命中。
 *   - 给面试官现场演示规则可解释性（matchedKeywords 是关键卖点）。
 * ----------------------------------------------------------------
 */
import { ref, reactive } from 'vue'
import { analyzeText } from '@/api/intent'
import { useTenantStore } from '@/store/tenant'
import type { IntentAnalysisResponse } from '@/types/intent'
import IntentBadge from '@/views/conversation/components/IntentBadge.vue'

const tenantStore = useTenantStore()

// 输入文本。
const messageText = ref('物流三天没更新了，再不处理我就投诉到 12315')
// 分析结果。
const result = ref<IntentAnalysisResponse | null>(null)
const loading = ref(false)

// 预设示例，方便快速演示不同意图。
const examples = reactive([
  { label: '物流查询', text: '我的订单物流到哪了，三天没更新' },
  { label: '退款', text: '我要退款，商品质量有问题' },
  { label: '投诉升级', text: '你们再不处理我就投诉到 12315 和消协' },
  { label: '政策咨询', text: '请问办理网约车平台备案需要准备什么材料' },
  { label: '技术故障', text: '系统登录不了，一直报 500 错误' },
  { label: '未识别', text: '今天天气真好啊' },
])

/** 执行分析。 */
async function onAnalyze(): Promise<void> {
  if (!messageText.value.trim()) return
  if (tenantStore.currentTenantId == null) return
  loading.value = true
  try {
    result.value = await analyzeText({
      tenantId: tenantStore.currentTenantId,
      messageText: messageText.value,
    })
  } finally {
    loading.value = false
  }
}

/** 点示例 -> 填入并立即分析。 */
async function useExample(text: string): Promise<void> {
  messageText.value = text
  await onAnalyze()
}

// 进入页面自动跑一次默认示例，让结果区不空。
onMounted(onAnalyze)
</script>

<template>
  <div class="page-container intent-debug">
    <div class="layout">
      <!-- 左：输入区 -->
      <div class="left cs-card">
        <div class="section-title">输入客户消息</div>
        <el-input
          v-model="messageText"
          type="textarea"
          :rows="6"
          placeholder="输入一段客户消息，模拟客服场景下用户说的话"
        />
        <div class="examples">
          <span class="ex-label">快速示例：</span>
          <el-tag
            v-for="ex in examples"
            :key="ex.label"
            class="ex-tag"
            effect="plain"
            @click="useExample(ex.text)"
          >
            {{ ex.label }}
          </el-tag>
        </div>
        <el-button
          type="primary"
          :loading="loading"
          @click="onAnalyze"
          style="margin-top: 12px"
        >
          <el-icon><Aim /></el-icon>
          <span>开始分析</span>
        </el-button>
      </div>

      <!-- 右：结果区 -->
      <div class="right cs-card" v-loading="loading">
        <div class="section-title">分析结果</div>

        <el-empty v-if="!result && !loading" description="点击“开始分析”查看结果" />

        <template v-if="result">
          <!-- 核心分类标签 -->
          <div class="result-block">
            <div class="block-label">核心分类</div>
            <div class="badge-row">
              <div class="badge-item">
                <span class="b-key">意图</span>
                <IntentBadge kind="intent" :value="result.intentCode" />
              </div>
              <div class="badge-item">
                <span class="b-key">风险</span>
                <IntentBadge kind="risk" :value="result.riskLevel" />
              </div>
              <div class="badge-item">
                <span class="b-key">情绪</span>
                <IntentBadge kind="sentiment" :value="result.sentiment" />
              </div>
              <div class="badge-item">
                <span class="b-key">路由建议</span>
                <IntentBadge kind="route" :value="result.routeTarget" />
              </div>
            </div>
          </div>

          <!-- 置信度 + 来源 + 是否升级 -->
          <div class="result-block">
            <div class="block-label">判定指标</div>
            <el-descriptions :column="2" border size="small">
              <el-descriptions-item label="业务类型">
                {{ result.businessType }}
              </el-descriptions-item>
              <el-descriptions-item label="分析来源">
                <el-tag size="small" effect="plain">{{ result.analysisSource }}</el-tag>
              </el-descriptions-item>
              <el-descriptions-item label="置信度">
                <el-progress
                  :percentage="Math.round(result.confidence * 100)"
                  :stroke-width="10"
                  style="width: 100%"
                />
              </el-descriptions-item>
              <el-descriptions-item label="是否升级主管">
                <el-tag :type="result.shouldEscalate ? 'danger' : 'info'" size="small">
                  {{ result.shouldEscalate ? '是（强制 ESCALATION_QUEUE）' : '否' }}
                </el-tag>
              </el-descriptions-item>
            </el-descriptions>
          </div>

          <!-- 命中关键词（规则可解释性的关键展示）-->
          <div class="result-block">
            <div class="block-label">
              命中关键词
              <span class="block-hint">（规则识别的“证据”，决定分类结果）</span>
            </div>
            <div class="keyword-row">
              <el-tag
                v-for="kw in result.matchedKeywords"
                :key="kw"
                type="warning"
                effect="light"
                class="kw-tag"
              >
                {{ kw }}
              </el-tag>
              <span v-if="result.matchedKeywords.length === 0" class="muted">
                未命中任何关键词（走 UNKNOWN 兜底）
              </span>
            </div>
          </div>

          <!-- 可读解释 -->
          <div class="result-block">
            <div class="block-label">解释</div>
            <div class="explanation">{{ result.explanation }}</div>
          </div>
        </template>
      </div>
    </div>
  </div>
</template>

<style scoped lang="scss">
.intent-debug {
  padding: 16px;
}
.layout {
  display: flex;
  gap: 16px;
  height: 100%;
}
.left {
  width: 40%;
  max-width: 480px;
  padding: 16px;
  display: flex;
  flex-direction: column;
}
.right {
  flex: 1;
  min-width: 0;
  padding: 16px;
  overflow-y: auto;
}
.section-title {
  font-size: 15px;
  font-weight: 600;
  margin-bottom: 12px;
}
.examples {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
  margin-top: 12px;
}
.ex-label {
  color: #909399;
  font-size: 13px;
}
.ex-tag {
  cursor: pointer;
}
.result-block {
  margin-bottom: 20px;
}
.block-label {
  font-weight: 600;
  font-size: 13px;
  color: #606266;
  margin-bottom: 8px;
}
.block-hint {
  font-weight: normal;
  color: #c0c4cc;
}
.badge-row {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
}
.badge-item {
  display: flex;
  flex-direction: column;
  gap: 6px;
  align-items: flex-start;
}
.b-key {
  font-size: 12px;
  color: #909399;
}
.keyword-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.kw-tag {
  font-size: 14px;
}
.explanation {
  background: #f5f7fa;
  padding: 10px 12px;
  border-radius: 6px;
  color: #303133;
  line-height: 1.6;
}
.muted {
  color: #c0c4cc;
  font-size: 13px;
}
@media (max-width: 900px) {
  .layout {
    flex-direction: column;
  }
  .left {
    width: 100%;
    max-width: none;
  }
}
</style>
