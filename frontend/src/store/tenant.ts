/**
 * 租户 Store（全局多租户上下文）
 * ====================================================================
 * 职责：
 *   1. 加载并缓存当前可选的租户列表。
 *   2. 维护“当前选中的租户 id”，并用 localStorage 持久化（刷新不丢）。
 *   3. 切换租户时清空与之绑定的业务上下文（如当前会话）。
 *
 * 为什么用 Pinia + 持久化：
 *   后端所有 /api/v1/cs/* 接口都强制带 tenantId（多租户隔离硬标准）。
 *   前端把“当前租户”作为全局唯一入口，所有页面从这里读 tenantId，
 *   避免每个组件各自维护一份、出现跨租户串数据的隐患。
 *
 * 持久化：用 pinia-plugin-persistedstate，配置在 createPinia 时注册。
 * ====================================================================
 */
import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { listActiveTenants } from '@/api/foundation'
import type { CsTenant } from '@/types/foundation'

export const useTenantStore = defineStore(
  'tenant',
  () => {
    /** 可选租户列表 */
    const tenants = ref<CsTenant[]>([])
    /** 当前选中的租户 id（持久化） */
    const currentTenantId = ref<number | null>(null)
    /** 租户列表加载状态 */
    const loading = ref(false)

    /** 当前租户对象（计算属性，租户列表变化时自动更新） */
    const currentTenant = computed<CsTenant | null>(() => {
      if (currentTenantId.value == null) return null
      return tenants.value.find((t) => t.id === currentTenantId.value) ?? null
    })

    /** 是否已选定租户（路由守卫用） */
    const hasTenant = computed(() => currentTenantId.value != null)

    /**
     * 拉取租户列表。
     * 应用启动时调用一次；租户列表一般稳定，不需要频繁刷新。
     * 如果当前未选租户且列表非空，默认选第一个。
     */
    async function loadTenants(autoSelectFirst = true): Promise<void> {
      loading.value = true
      try {
        tenants.value = await listActiveTenants()
        // 首次加载且未选租户时，自动选第一个，避免用户卡在“请选租户”。
        if (autoSelectFirst && currentTenantId.value == null && tenants.value.length > 0) {
          currentTenantId.value = tenants.value[0].id
        }
        // 校验持久化的 tenantId 是否仍存在于最新列表（防止租户被禁用后残留）。
        if (
          currentTenantId.value != null &&
          !tenants.value.some((t) => t.id === currentTenantId.value)
        ) {
          currentTenantId.value = tenants.value[0]?.id ?? null
        }
      } finally {
        loading.value = false
      }
    }

    /** 切换当前租户。 */
    function setCurrentTenant(tenantId: number): void {
      currentTenantId.value = tenantId
    }

    return {
      tenants,
      currentTenantId,
      loading,
      currentTenant,
      hasTenant,
      loadTenants,
      setCurrentTenant,
    }
  },
  {
    // 只持久化 currentTenantId；租户列表每次启动重新拉取，避免用到过期数据。
    persist: {
      key: 'cs-tenant',
      pick: ['currentTenantId'],
    },
  },
)
