<script setup lang="ts">
/** 顶部上下文栏：页面层级、租户、演示身份和安全退出。 */
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Expand, Fold } from '@element-plus/icons-vue'
import { useTenantStore } from '@/store/tenant'
import { useConversationStore } from '@/store/conversation'
import { useAuthStore, type WorkspaceRole } from '@/store/auth'

defineProps<{ collapsed: boolean }>()
const emit = defineEmits<{ (e: 'toggle'): void }>()
const route = useRoute()
const router = useRouter()
const tenantStore = useTenantStore()
const conversationStore = useConversationStore()
const authStore = useAuthStore()
const pageTitle = computed(() => String(route.meta.title || '工作台'))
const domainLabel = computed(() => authStore.role === 'passenger' ? '乘客端' : authStore.role === 'customer_service' ? '客服工作台' : '管理控制台')

function onTenantChange(tenantId: number): void { tenantStore.setCurrentTenant(tenantId); conversationStore.reset() }
async function switchRole(role: WorkspaceRole): Promise<void> { authStore.switchRole(role); await router.push(authStore.workspaceHome) }
async function logout(): Promise<void> { authStore.logout(); await router.replace('/login') }
</script>

<template>
  <div class="header">
    <div class="header-left"><el-button text class="collapse-btn" aria-label="折叠导航" @click="emit('toggle')"><el-icon size="19"><component :is="collapsed ? Expand : Fold" /></el-icon></el-button><div class="breadcrumb"><small>{{ domainLabel }}</small><strong>{{ pageTitle }}</strong></div></div>
    <div class="header-right">
      <div class="environment"><span/>Mock 环境</div>
      <el-select v-if="authStore.role !== 'passenger'" :model-value="tenantStore.currentTenantId" placeholder="选择租户" :loading="tenantStore.loading" class="tenant-select" @change="onTenantChange"><el-option v-for="tenant in tenantStore.tenants" :key="tenant.id" :label="tenant.tenantName" :value="tenant.id" /></el-select>
      <el-tooltip content="通知"><el-button text circle><el-badge is-dot><el-icon><Bell /></el-icon></el-badge></el-button></el-tooltip>
      <el-dropdown @command="switchRole"><button class="user-menu"><span class="user-avatar">{{ authStore.displayName.slice(0,1) }}</span><span class="user-copy"><b>{{ authStore.displayName }}</b><small>切换演示身份</small></span><el-icon><ArrowDown /></el-icon></button><template #dropdown><el-dropdown-menu><el-dropdown-item command="passenger">乘客端</el-dropdown-item><el-dropdown-item command="customer_service">客服工作台</el-dropdown-item><el-dropdown-item command="tenant_admin">管理控制台</el-dropdown-item><el-dropdown-item divided @click="logout">安全退出</el-dropdown-item></el-dropdown-menu></template></el-dropdown>
    </div>
  </div>
</template>

<style scoped lang="scss">
.header { height:100%; padding:0 18px; display:flex; align-items:center; justify-content:space-between; gap:14px; }.header-left,.header-right { display:flex; align-items:center; gap:10px; }.collapse-btn { padding:6px; }.breadcrumb small,.breadcrumb strong,.user-copy b,.user-copy small { display:block; }.breadcrumb small { color:#91a1a8; font-size:9px; }.breadcrumb strong { margin-top:2px; color:#173240; font-size:14px; }.environment { padding:5px 9px; border:1px solid #f2d49f; border-radius:20px; color:#a86e18; background:#fff9ed; font-size:9px; }.environment span { display:inline-block; width:6px; height:6px; margin-right:5px; border-radius:50%; background:#efae3b; }.tenant-select { width:170px; }.user-menu { border:0; padding:5px; background:transparent; display:flex; align-items:center; gap:8px; color:#516b77; cursor:pointer; }.user-avatar { width:31px; height:31px; border-radius:9px; display:grid; place-items:center; background:#dff3f0; color:#0f766e; font-weight:800; }.user-copy { text-align:left; }.user-copy b { color:#24424f; font-size:11px; }.user-copy small { margin-top:2px; color:#91a0a6; font-size:8px; }
@media(max-width:760px){.environment,.tenant-select,.user-copy{display:none}.header{padding:0 10px}.breadcrumb small{display:none}}
</style>
