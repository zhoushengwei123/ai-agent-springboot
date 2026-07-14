<script setup lang="ts">
/**
 * RAG 调试台
 * ----------------------------------------------------------------
 * 对应后端阶段 3：POST /api/v1/cs/rag/chat
 *
 * 用途：选择知识空间，输入问题，展示完整的 RAG 检索问答结果：
 *   - 命中状态（HIT / LOW_CONFIDENCE / NO_HIT）
 *   - 答案正文（命中=基于片段拼接的接地答案；未命中=兜底话术，绝不编造）
 *   - 引用来源列表（citation，含文档标题/章节/页码/分数/正文）
 *   - 召回 chunk 时间线（retrievedChunks，含 chunkType/score/预览）
 *   - queryId（检索日志追溯）
 *
 * 这是阶段 3 硬规则的可视化验证器：
 *   “HIT 必返 citations；NO_HIT 返兜底不编造”——在 UI 上清晰可见。
 *
 * 空间来源：useKnowledgeStore 本地缓存（阶段3后端无 list 接口）。
 * ----------------------------------------------------------------
 */
import { ref, computed } from 'vue'
import { ragChat } from '@/api/rag'
import { useTenantStore } from '@/store/tenant'
import { useKnowledgeStore } from '@/store/knowledge'
import type { CustomerRagChatResponse } from '@/types/rag'
import type { KnowledgeSpace } from '@/types/rag'
import IntentBadge from '@/views/conversation/components/IntentBadge.vue'

const tenantStore = useTenantStore()
const knowledgeStore = useKnowledgeStore()

// 当前租户下的可选空间。
const spaceList = computed<KnowledgeSpace[]>(() =>
  tenantStore.currentTenantId != null
    ? knowledgeStore.filterByTenant(tenantStore.currentTenantId)
    : [],
)

// 查询参数。
const selectedSpaceId = ref<number | null>(null)
const question = ref('七天无理由退货需要满足什么条件？')
const topK = ref(5)
const minSimilarity = ref(0.45)
const loading = ref(false)

// 问答结果。
const result = ref<CustomerRagChatResponse | null>(null)

// 多轮问答历史（前端内存）。
interface QaTurn {
  question: string
  answer: string
  hitStatus: string
  citations: CustomerRagChatResponse['citations']
}
const history = ref<QaTurn[]>([])

/** 执行问答。 */
async function onAsk(): Promise<void> {
  if (!question.value.trim() || selectedSpaceId.value == null) return
  if (tenantStore.currentTenantId == null) return

  loading.value = true
  try {
    const res = await ragChat({
      tenantId: tenantStore.currentTenantId,
      knowledgeSpaceId: selectedSpaceId.value,
      // 不传 conversationId —— 调试场景不污染会话链路。
      question: question.value,
      topK: topK.value,
      minSimilarity: minSimilarity.value,
    })
    result.value = res
    // 推入历史。
    history.value.unshift({
      question: question.value,
      answer: res.answer,
      hitStatus: res.hitStatus,
      citations: res.citations,
    })
  } finally {
    loading.value = false
  }
}

// 默认进入时若有空间，自动选第一个。
watch(
  spaceList,
  (list) => {
    if (selectedSpaceId.value == null && list.length > 0) {
      selectedSpaceId.value = list[0].id
    }
  },
  { immediate: true },
)
</script>

<template>
  <div class="page-container rag-debug">
    <!-- 顶部控制栏：选空间 + 问题 + 参数 -->
    <div class="cs-card control-bar">
      <div class="control-row">
        <div class="control-item">
          <span class="c-label">知识空间</span>
          <el-select
            v-model="selectedSpaceId"
            placeholder="请选择知识空间"
            style="width: 240px"
            :disabled="spaceList.length === 0"
          >
            <el-option
              v-for="s in spaceList"
              :key="s.id"
              :label="`${s.spaceName}（#${s.id}）`"
              :value="s.id"
            />
          </el-select>
          <el-tag v-if="spaceList.length === 0" type="warning" size="small" effect="plain">
            暂无空间，请先到“知识库”页面创建并导入文档
          </el-tag>
        </div>
      </div>
      <div class="control-row">
        <div class="control-item grow">
          <span class="c-label">问题</span>
          <el-input
            v-model="question"
            placeholder="如：七天无理由退货需要满足什么条件？"
            @keydown.enter="onAsk"
          />
        </div>
        <el-button type="primary" :loading="loading" :disabled="!selectedSpaceId" @click="onAsk">
          <el-icon><Search /></el-icon><span>检索问答</span>
        </el-button>
      </div>
      <div class="control-row">
        <div class="control-item">
          <span class="c-label">topK</span>
          <el-input-number v-model="topK" :min="1" :max="20" size="small" />
        </div>
        <div class="control-item">
          <span class="c-label">最低相似度</span>
          <el-input-number v-model="minSimilarity" :min="0" :max="1" :step="0.05" size="small" />
        </div>
      </div>
    </div>

    <div class="content-area">
      <!-- 无空间时的引导 -->
      <div v-if="spaceList.length === 0" class="cs-card empty-full">
        <el-empty description="当前租户暂无知识空间，请先到“知识库”页面创建空间并导入文档" />
      </div>

      <template v-else>
        <!-- 当前结果 -->
        <div class="cs-card result-card" v-loading="loading">
          <div class="card-head">
            <span class="title">当前问答结果</span>
            <template v-if="result">
              <IntentBadge kind="hitStatus" :value="result.hitStatus" />
              <span class="muted small">queryId: {{ result.queryId }}</span>
            </template>
          </div>

          <el-empty
            v-if="!result && !loading"
            description="输入问题后点击“检索问答”"
            :image-size="60"
          />

          <template v-if="result">
            <!-- 答案 -->
            <div class="block">
              <div class="block-title">回答</div>
              <div :class="['answer', result.hitStatus]">
                {{ result.answer }}
              </div>
              <div class="answer-hint muted small">
                <template v-if="result.hitStatus === 'HIT'">
                  ✓ 命中：答案基于检索到的知识片段拼接，未编造
                </template>
                <template v-else-if="result.hitStatus === 'LOW_CONFIDENCE'">
                  △ 低置信度：检索到片段但相似度不足，已转兜底话术
                </template>
                <template v-else>
                  ✗ 未命中：未检索到相关知识，已返回兜底建议（转人工）
                </template>
              </div>
            </div>

            <!-- 引用来源 citations（阶段3硬规则：HIT 必有）-->
            <div class="block">
              <div class="block-title">
                引用来源 (Citations)
                <span class="block-hint">（{{ result.citations.length }} 条，答案的“证据”）</span>
              </div>
              <el-empty
                v-if="result.citations.length === 0"
                description="无引用来源（未命中或低置信度）"
                :image-size="40"
              />
              <div v-else class="citation-list">
                <div v-for="(c, idx) in result.citations" :key="c.chunkId" class="citation-item">
                  <div class="cite-head">
                    <span class="cite-no">[{{ idx + 1 }}]</span>
                    <span class="cite-title">{{ c.documentTitle }}</span>
                    <el-tag v-if="c.sectionTitle" size="small" effect="plain">
                      {{ c.sectionTitle }}
                    </el-tag>
                    <span v-if="c.pageStart" class="muted small">
                      第 {{ c.pageStart }}<template v-if="c.pageEnd !== c.pageStart">-{{ c.pageEnd }}</template> 页
                    </span>
                    <span class="cite-score">分数 {{ c.score.toFixed(3) }}</span>
                  </div>
                  <div class="cite-text">{{ c.citationText }}</div>
                </div>
              </div>
            </div>

            <!-- 召回 chunk 时间线（retrievedChunks）-->
            <div class="block">
              <div class="block-title">
                召回 Chunk 时间线
                <span class="block-hint">（{{ result.retrievedChunks.length }} 条，按分数排序）</span>
              </div>
              <el-empty
                v-if="result.retrievedChunks.length === 0"
                description="无召回"
                :image-size="40"
              />
              <div v-else class="chunk-timeline">
                <div
                  v-for="(chunk, idx) in result.retrievedChunks"
                  :key="chunk.chunkId"
                  class="chunk-row"
                >
                  <div class="chunk-rank">{{ idx + 1 }}</div>
                  <div class="chunk-content">
                    <div class="chunk-head">
                      <el-tag size="small" effect="plain">{{ chunk.chunkType }}</el-tag>
                      <span class="muted small text-ellipsis">{{ chunk.stableChunkKey }}</span>
                      <span class="chunk-score">
                        <el-progress
                          :percentage="Math.round(chunk.score * 100)"
                          :stroke-width="6"
                          :show-text="false"
                          style="width: 80px"
                        />
                        <span class="muted small">{{ chunk.score.toFixed(3) }}</span>
                      </span>
                    </div>
                    <div class="chunk-preview">{{ chunk.contentPreview }}</div>
                  </div>
                </div>
              </div>
            </div>
          </template>
        </div>

        <!-- 历史问答 -->
        <div v-if="history.length > 0" class="cs-card history-card">
          <div class="card-head">
            <span class="title">历史问答</span>
            <span class="muted small">（本次会话内）</span>
          </div>
          <div class="history-list">
            <div v-for="(h, idx) in history" :key="idx" class="history-item">
              <div class="h-q">
                <span class="h-role">问</span>{{ h.question }}
              </div>
              <div class="h-a">
                <span class="h-role">答</span>
                <IntentBadge kind="hitStatus" :value="h.hitStatus" />
                <span class="h-answer">{{ h.answer }}</span>
              </div>
            </div>
          </div>
        </div>
      </template>
    </div>
  </div>
</template>

<style scoped lang="scss">
.rag-debug {
  padding: 16px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.control-bar {
  padding: 14px 16px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.control-row {
  display: flex;
  align-items: center;
  gap: 12px;
}
.control-item {
  display: flex;
  align-items: center;
  gap: 8px;
  &.grow {
    flex: 1;
    .el-input {
      flex: 1;
    }
  }
}
.c-label {
  font-size: 13px;
  color: #606266;
  white-space: nowrap;
  min-width: 56px;
}
.content-area {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 16px;
  overflow-y: auto;
}
.empty-full {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 300px;
}
.result-card {
  padding: 0 16px 16px;
}
.card-head {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 0;
  border-bottom: 1px solid #f0f0f0;
  margin-bottom: 14px;
  .title {
    font-weight: 600;
    font-size: 15px;
  }
}
.block {
  margin-bottom: 20px;
}
.block-title {
  font-weight: 600;
  font-size: 13px;
  color: #606266;
  margin-bottom: 8px;
}
.block-hint {
  font-weight: normal;
  color: #c0c4cc;
}
.answer {
  padding: 12px 14px;
  border-radius: 6px;
  line-height: 1.7;
  font-size: 14px;
  background: #f0f9eb;
  border-left: 3px solid #67c23a;
}
.answer.LOW_CONFIDENCE {
  background: #fdf6ec;
  border-left-color: #e6a23c;
}
.answer.NO_HIT {
  background: #fef0f0;
  border-left-color: #f56c6c;
  color: #909399;
}
.answer-hint {
  margin-top: 6px;
}
.citation-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.citation-item {
  border: 1px solid #ebeef5;
  border-radius: 6px;
  padding: 10px 12px;
  background: #fafafa;
}
.cite-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
  flex-wrap: wrap;
}
.cite-no {
  font-weight: 700;
  color: #409eff;
}
.cite-title {
  font-weight: 600;
  font-size: 13px;
}
.cite-score {
  margin-left: auto;
  color: #e6a23c;
  font-size: 12px;
}
.cite-text {
  font-size: 13px;
  color: #606266;
  line-height: 1.6;
  white-space: pre-wrap;
}
.chunk-timeline {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.chunk-row {
  display: flex;
  gap: 10px;
  padding: 8px 10px;
  border-radius: 6px;
  background: #fafafa;
}
.chunk-rank {
  width: 22px;
  height: 22px;
  border-radius: 50%;
  background: #409eff;
  color: #fff;
  font-size: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  font-weight: 600;
}
.chunk-content {
  flex: 1;
  min-width: 0;
}
.chunk-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
}
.chunk-score {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 6px;
}
.chunk-preview {
  font-size: 12px;
  color: #909399;
  line-height: 1.5;
  overflow: hidden;
  text-overflow: ellipsis;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}
.history-card {
  padding: 0 16px 12px;
}
.history-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.history-item {
  padding: 8px 10px;
  background: #fafafa;
  border-radius: 6px;
}
.h-q,
.h-a {
  font-size: 13px;
  line-height: 1.6;
  display: flex;
  align-items: flex-start;
  gap: 8px;
}
.h-a {
  margin-top: 4px;
}
.h-role {
  flex-shrink: 0;
  width: 18px;
  height: 18px;
  border-radius: 50%;
  background: #c0c4cc;
  color: #fff;
  font-size: 11px;
  display: flex;
  align-items: center;
  justify-content: center;
}
.h-answer {
  flex: 1;
}
.muted {
  color: #909399;
}
.small {
  font-size: 12px;
}
</style>
