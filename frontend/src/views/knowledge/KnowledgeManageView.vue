<script setup lang="ts">
/**
 * 知识库管理页
 * ----------------------------------------------------------------
 * 对应后端阶段 3：
 *   POST /api/v1/cs/rag/spaces                 创建知识空间
 *   POST /api/v1/cs/rag/documents/import-text   导入文本文档（切片+向量化）
 *
 * 布局：左 空间列表（本地缓存） + 右 当前空间下的导入文档表单 + 最近导入记录。
 *
 * 重要说明（必读）：
 *   后端阶段 3 没有“列出知识空间 / 列出文档”的 GET 接口，
 *   所以前端用 useKnowledgeStore 在 localStorage 维护已创建空间列表。
 *   这是前端侧的妥协方案，多端不同步；后端补 GET 接口后可直接替换。
 * ----------------------------------------------------------------
 */
import { ref, computed } from 'vue'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { createSpace, importTextDocument } from '@/api/rag'
import { useTenantStore } from '@/store/tenant'
import { useKnowledgeStore } from '@/store/knowledge'
import type {
  CreateKnowledgeSpaceRequest,
  ImportTextDocumentRequest,
  ImportTextDocumentResponse,
} from '@/types/rag'
import type { KnowledgeSpace } from '@/types/rag'

const tenantStore = useTenantStore()
const knowledgeStore = useKnowledgeStore()

/* ----------------------------- 空间列表（本地缓存） ----------------------------- */
// 仅展示当前租户下的空间，保证多租户隔离。
const spaceList = computed<KnowledgeSpace[]>(() =>
  tenantStore.currentTenantId != null
    ? knowledgeStore.filterByTenant(tenantStore.currentTenantId)
    : [],
)

const selectedSpaceId = ref<number | null>(null)
const selectedSpace = computed(
  () => spaceList.value.find((s) => s.id === selectedSpaceId.value) ?? null,
)

/* ----------------------------- 创建空间表单 ----------------------------- */
const createVisible = ref(false)
const createFormRef = ref<FormInstance>()
const createForm = reactive<{
  spaceCode: string
  spaceName: string
  spaceType: string
}>({
  spaceCode: '',
  spaceName: '',
  spaceType: 'POLICY',
})
const createRules: FormRules = {
  spaceCode: [{ required: true, message: '请输入空间编码', trigger: 'blur' }],
  spaceName: [{ required: true, message: '请输入空间名称', trigger: 'blur' }],
  spaceType: [{ required: true, message: '请选择空间类型', trigger: 'change' }],
}
const spaceTypeOptions = [
  { value: 'POLICY', label: '政策/制度' },
  { value: 'PRODUCT', label: '产品文档' },
  { value: 'FAQ', label: '常见问题' },
  { value: 'MANUAL', label: '操作手册' },
]
const creating = ref(false)

async function onCreateSpace(): Promise<void> {
  if (!createFormRef.value) return
  const valid = await createFormRef.value.validate().catch(() => false)
  if (!valid || tenantStore.currentTenantId == null) return

  creating.value = true
  try {
    const body: CreateKnowledgeSpaceRequest = {
      tenantId: tenantStore.currentTenantId,
      spaceCode: createForm.spaceCode,
      spaceName: createForm.spaceName,
      spaceType: createForm.spaceType,
    }
    const space = await createSpace(body)
    knowledgeStore.addSpace(space) // 写入本地缓存
    ElMessage.success(`知识空间已创建：${space.spaceName}`)
    createVisible.value = false
    selectedSpaceId.value = space.id // 自动选中新空间
  } finally {
    creating.value = false
  }
}

function openCreateDialog(): void {
  createForm.spaceCode = ''
  createForm.spaceName = ''
  createForm.spaceType = 'POLICY'
  createVisible.value = true
}

/* ----------------------------- 导入文档表单 ----------------------------- */
const importFormRef = ref<FormInstance>()
const importForm = reactive<{
  documentKey: string
  title: string
  sourceType: string
  sourceUri: string
  content: string
  activate: boolean
}>({
  documentKey: '',
  title: '',
  sourceType: 'TEXT',
  sourceUri: 'inline:text',
  content: '',
  activate: true,
})
const importRules: FormRules = {
  documentKey: [{ required: true, message: '请输入文档 Key', trigger: 'blur' }],
  title: [{ required: true, message: '请输入标题', trigger: 'blur' }],
  sourceType: [{ required: true, message: '请输入来源类型', trigger: 'blur' }],
  sourceUri: [{ required: true, message: '请输入来源 URI', trigger: 'blur' }],
  content: [{ required: true, message: '请输入正文内容', trigger: 'blur' }],
}
const importing = ref(false)

// 最近导入记录（前端内存，刷新不保留；只展示本次会话的导入历史）。
const importHistory = ref<ImportTextDocumentResponse[]>([])

async function onImport(): Promise<void> {
  if (!importFormRef.value || selectedSpaceId.value == null) return
  const valid = await importFormRef.value.validate().catch(() => false)
  if (!valid || tenantStore.currentTenantId == null) return

  importing.value = true
  try {
    const body: ImportTextDocumentRequest = {
      tenantId: tenantStore.currentTenantId,
      knowledgeSpaceId: selectedSpaceId.value,
      documentKey: importForm.documentKey,
      title: importForm.title,
      sourceType: importForm.sourceType,
      sourceUri: importForm.sourceUri,
      content: importForm.content,
      activate: importForm.activate,
    }
    const res = await importTextDocument(body)
    // 插入到历史顶部。
    importHistory.value.unshift(res)
    ElMessage.success(
      `导入完成：切片 ${res.chunkCount}，向量 ${res.embeddingCount}，版本 ${res.versionStatus}`,
    )
    // 清空正文，保留其它字段方便连续导入。
    importForm.content = ''
  } finally {
    importing.value = false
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
  <div class="page-container knowledge-page">
    <div class="layout">
      <!-- 左：空间列表 -->
      <div class="left cs-card">
        <div class="card-head">
          <span class="title">知识空间</span>
          <el-button type="primary" size="small" @click="openCreateDialog">
            <el-icon><Plus /></el-icon><span>新建</span>
          </el-button>
        </div>
        <div class="space-list">
          <el-empty
            v-if="spaceList.length === 0"
            description="暂无空间，请先新建"
            :image-size="60"
          />
          <div
            v-for="s in spaceList"
            :key="s.id"
            :class="['space-item', { active: s.id === selectedSpaceId }]"
            @click="selectedSpaceId = s.id"
          >
            <div class="space-name text-ellipsis">{{ s.spaceName }}</div>
            <div class="space-meta">
              <el-tag size="small" effect="plain">{{ s.spaceType }}</el-tag>
              <span class="muted">#{{ s.id }}</span>
            </div>
            <div class="space-code text-ellipsis muted">{{ s.spaceCode }}</div>
          </div>
        </div>
      </div>

      <!-- 右：导入文档表单 + 历史 -->
      <div class="right">
        <div v-if="!selectedSpace" class="cs-card empty-right">
          <el-empty description="请从左侧选择或新建一个知识空间" />
        </div>
        <template v-else>
          <!-- 导入表单 -->
          <div class="cs-card import-card">
            <div class="card-head">
              <span class="title">导入文本文档</span>
              <span class="muted small">
                目标空间：{{ selectedSpace.spaceName }}（#{{ selectedSpace.id }}）
              </span>
            </div>
            <el-form
              ref="importFormRef"
              :model="importForm"
              :rules="importRules"
              label-width="100px"
              class="import-form"
            >
              <div class="form-row">
                <el-form-item label="文档 Key" prop="documentKey">
                  <el-input
                    v-model="importForm.documentKey"
                    placeholder="文档唯一标识，如 refund-policy-v1"
                  />
                </el-form-item>
                <el-form-item label="标题" prop="title">
                  <el-input v-model="importForm.title" placeholder="如：退款政策" />
                </el-form-item>
              </div>
              <div class="form-row">
                <el-form-item label="来源类型" prop="sourceType">
                  <el-input v-model="importForm.sourceType" placeholder="如 TEXT / MANUAL" />
                </el-form-item>
                <el-form-item label="来源 URI" prop="sourceUri">
                  <el-input v-model="importForm.sourceUri" placeholder="如 inline:text" />
                </el-form-item>
              </div>
              <el-form-item label="正文内容" prop="content">
                <el-input
                  v-model="importForm.content"
                  type="textarea"
                  :rows="8"
                  placeholder="粘贴知识正文。会自动切片、向量化、写入 pgvector"
                />
              </el-form-item>
              <el-form-item label="立即激活">
                <el-switch v-model="importForm.activate" />
                <span class="muted small" style="margin-left: 8px">
                  开启后该版本切为 ACTIVE 并归档旧版本，RAG 检索立即生效
                </span>
              </el-form-item>
              <div class="import-actions">
                <el-button
                  type="primary"
                  :loading="importing"
                  :disabled="!importForm.content"
                  @click="onImport"
                >
                  <el-icon><Upload /></el-icon>
                  <span>开始导入</span>
                </el-button>
              </div>
            </el-form>
          </div>

          <!-- 导入历史 -->
          <div class="cs-card history-card">
            <div class="card-head">
              <span class="title">最近导入记录</span>
              <span class="muted small">（本次会话内）</span>
            </div>
            <el-empty
              v-if="importHistory.length === 0"
              description="暂无导入记录"
              :image-size="50"
            />
            <el-table v-else :data="importHistory" size="small" border>
              <el-table-column prop="documentKey" label="文档Key" min-width="140" />
              <el-table-column prop="documentId" label="文档ID" width="90" />
              <el-table-column prop="versionNo" label="版本" width="70" />
              <el-table-column prop="chunkCount" label="切片数" width="80" />
              <el-table-column prop="embeddingCount" label="向量数" width="80" />
              <el-table-column prop="versionStatus" label="版本状态" width="100">
                <template #default="{ row }">
                  <el-tag :type="row.versionStatus === 'ACTIVE' ? 'success' : 'info'" size="small">
                    {{ row.versionStatus }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="activated" label="已激活" width="70">
                <template #default="{ row }">
                  <el-tag :type="row.activated ? 'success' : 'info'" size="small" effect="plain">
                    {{ row.activated ? '是' : '否' }}
                  </el-tag>
                </template>
              </el-table-column>
            </el-table>
          </div>
        </template>
      </div>
    </div>

    <!-- 创建空间对话框 -->
    <el-dialog v-model="createVisible" title="新建知识空间" width="460px">
      <el-form ref="createFormRef" :model="createForm" :rules="createRules" label-width="84px">
        <el-form-item label="空间编码" prop="spaceCode">
          <el-input v-model="createForm.spaceCode" placeholder="如 RETAIL_POLICY" />
        </el-form-item>
        <el-form-item label="空间名称" prop="spaceName">
          <el-input v-model="createForm.spaceName" placeholder="如 电商售后政策库" />
        </el-form-item>
        <el-form-item label="空间类型" prop="spaceType">
          <el-select v-model="createForm.spaceType" style="width: 100%">
            <el-option
              v-for="o in spaceTypeOptions"
              :key="o.value"
              :label="o.label"
              :value="o.value"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="onCreateSpace">创建</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped lang="scss">
.knowledge-page {
  padding: 16px;
}
.layout {
  display: flex;
  gap: 16px;
  height: 100%;
}
.left {
  width: 280px;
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
.space-list {
  flex: 1;
  overflow-y: auto;
  padding: 8px;
}
.space-item {
  padding: 10px 12px;
  border-radius: 6px;
  cursor: pointer;
  margin-bottom: 6px;
  &:hover {
    background: #f5f7fa;
  }
  &.active {
    background: #ecf5ff;
    border-left: 3px solid #409eff;
  }
}
.space-name {
  font-weight: 600;
  font-size: 13px;
  margin-bottom: 4px;
}
.space-meta {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 2px;
}
.space-code {
  font-size: 12px;
}
.right {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 16px;
  overflow-y: auto;
}
.empty-right {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
}
.import-card {
  padding: 0 16px 16px;
}
.import-form {
  padding-top: 12px;
}
.form-row {
  display: flex;
  gap: 12px;
  :deep(.el-form-item) {
    flex: 1;
  }
}
.import-actions {
  text-align: right;
}
.history-card {
  padding-bottom: 12px;
}
.muted {
  color: #909399;
}
.small {
  font-size: 12px;
}
</style>
