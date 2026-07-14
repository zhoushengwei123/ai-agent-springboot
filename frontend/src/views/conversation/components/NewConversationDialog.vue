<script setup lang="ts">
/**
 * 新建会话对话框
 * ----------------------------------------------------------------
 * 流程：选客户 -> 选渠道 -> 填首条消息 -> 提交 POST /foundation/conversations。
 *
 * 创建成功后后端会把首条消息走阶段2意图识别，
 * 所以新建的会话一进列表就带 intent/risk —— 这里创建后立即 emit created，
 * 父组件选中它并加载详情即可看到回写效果。
 *
 * 客户下拉：远程分页搜索（pageCustomers），避免一次性拉全量。
 * ----------------------------------------------------------------
 */
import { ref, reactive, watch } from 'vue'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { pageCustomers, createConversation } from '@/api/foundation'
import { useTenantStore } from '@/store/tenant'
import type { CsCustomer, CsConversation, CreateConversationRequest } from '@/types/foundation'

const props = defineProps<{
  modelValue: boolean
}>()
const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'created', conv: CsConversation): void
}>()

const tenantStore = useTenantStore()
const formRef = ref<FormInstance>()
const submitting = ref(false)

const form = reactive<{
  customerId: number | null
  channelType: string
  firstMessage: string
}>({
  customerId: null,
  channelType: 'WEB',
  firstMessage: '',
})

const rules: FormRules = {
  customerId: [{ required: true, message: '请选择客户', trigger: 'change' }],
  channelType: [{ required: true, message: '请选择渠道', trigger: 'change' }],
  firstMessage: [{ required: true, message: '请输入首条消息', trigger: 'blur' }],
}

// 渠道类型（后端无强枚举约束，这里给常用选项）。
const channelOptions = ['WEB', 'APP', 'WECHAT', 'PHONE', 'EMAIL']

/* ----------------------------- 客户远程搜索 ----------------------------- */
const customerOptions = ref<CsCustomer[]>([])
const customerLoading = ref(false)

/** 远程搜索客户（输入关键字时触发）。 */
async function searchCustomers(keyword = ''): Promise<void> {
  if (tenantStore.currentTenantId == null) return
  customerLoading.value = true
  try {
    const res = await pageCustomers({
      tenantId: tenantStore.currentTenantId,
      keyword: keyword || undefined,
      pageNo: 1,
      pageSize: 20,
    })
    customerOptions.value = res.records
  } finally {
    customerLoading.value = false
  }
}

// 对话框打开时预加载一批客户，方便直接选择。
watch(
  () => props.modelValue,
  (visible) => {
    if (visible) {
      form.customerId = null
      form.channelType = 'WEB'
      form.firstMessage = ''
      searchCustomers()
    }
  },
)

function close(): void {
  emit('update:modelValue', false)
}

async function onSubmit(): Promise<void> {
  if (!formRef.value) return
  // 表单校验
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return
  if (tenantStore.currentTenantId == null || form.customerId == null) {
    ElMessage.warning('租户或客户缺失')
    return
  }

  submitting.value = true
  try {
    const body: CreateConversationRequest = {
      tenantId: tenantStore.currentTenantId,
      customerId: form.customerId,
      channelType: form.channelType,
      firstMessage: form.firstMessage,
    }
    const conv = await createConversation(body)
    ElMessage.success('会话已创建')
    emit('created', conv)
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    title="新建客服会话"
    width="520px"
    @update:model-value="(v: boolean) => emit('update:modelValue', v)"
  >
    <el-form ref="formRef" :model="form" :rules="rules" label-width="84px">
      <el-form-item label="客户" prop="customerId">
        <el-select
          v-model="form.customerId"
          filterable
          remote
          reserve-keyword
          clearable
          placeholder="输入编号或名称搜索"
          :remote-method="searchCustomers"
          :loading="customerLoading"
          style="width: 100%"
        >
          <el-option
            v-for="c in customerOptions"
            :key="c.id"
            :label="`${c.customerName}（${c.customerNo}）`"
            :value="c.id"
          />
        </el-select>
      </el-form-item>

      <el-form-item label="渠道" prop="channelType">
        <el-select v-model="form.channelType" style="width: 100%">
          <el-option v-for="ch in channelOptions" :key="ch" :label="ch" :value="ch" />
        </el-select>
      </el-form-item>

      <el-form-item label="首条消息" prop="firstMessage">
        <el-input
          v-model="form.firstMessage"
          type="textarea"
          :rows="3"
          placeholder="例如：我的订单物流三天没更新，麻烦帮我看看"
        />
      </el-form-item>
    </el-form>

    <template #footer>
      <el-button @click="close">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="onSubmit">创建</el-button>
    </template>
  </el-dialog>
</template>
