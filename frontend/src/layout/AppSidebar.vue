<script setup lang="ts">
/** 按当前演示角色展示对应工作域，并按业务域分组，避免管理端长菜单失去层次。 */
import { computed } from 'vue'
import { useRoute, type RouteRecordRaw } from 'vue-router'
import { routes } from '@/router'
import { useAuthStore } from '@/store/auth'

defineProps<{ collapsed: boolean }>()
const route = useRoute()
const authStore = useAuthStore()
const domain = computed(() => authStore.role === 'passenger' ? 'passenger' : authStore.role === 'customer_service' ? 'service' : 'admin')
const groups = computed(() => {
  const root = routes.find((item: RouteRecordRaw) => item.path === '/')
  const visible = (root?.children ?? []).filter((item) => item.meta?.domain === domain.value && !item.meta?.hidden)
  const map = new Map<string, RouteRecordRaw[]>()
  visible.forEach((item) => {
    const group = String(item.meta?.group ?? '功能')
    map.set(group, [...(map.get(group) ?? []), item])
  })
  return [...map.entries()].map(([name, items]) => ({ name, items }))
})
</script>

<template>
  <aside class="sidebar">
    <div class="logo"><span class="logo-mark">EA</span><div v-show="!collapsed"><strong>Enterprise Agent</strong><small>智能体治理平台</small></div></div>
    <el-scrollbar class="menu-scroll">
      <nav v-for="group in groups" :key="group.name" class="menu-group">
        <p v-show="!collapsed">{{ group.name }}</p>
        <router-link v-for="item in group.items" :key="item.path" :to="`/${item.path}`" :class="['menu-item', { active: route.path === `/${item.path}` }]" :title="String(item.meta?.title)">
          <el-icon><component :is="item.meta?.icon" /></el-icon><span v-show="!collapsed">{{ item.meta?.title }}</span>
        </router-link>
      </nav>
    </el-scrollbar>
    <div class="sidebar-foot" :class="{ compact: collapsed }"><span class="health-dot"/><div v-show="!collapsed"><b>系统运行正常</b><small>6 / 6 核心服务健康</small></div></div>
  </aside>
</template>

<style scoped lang="scss">
.sidebar { height:100%; display:flex; flex-direction:column; color:#bed0d7; background:#092535; }.logo { height:70px; flex:0 0 auto; padding:0 17px; display:flex; align-items:center; gap:11px; border-bottom:1px solid rgba(255,255,255,.06); }.logo-mark { width:36px; height:36px; flex:0 0 auto; border-radius:10px; display:grid; place-items:center; background:#35c6b4; color:#062d36; font-weight:900; letter-spacing:-.06em; }.logo strong,.logo small { display:block; white-space:nowrap; }.logo strong { color:white; font-size:13px; }.logo small { margin-top:2px; color:#688894; font-size:9px; letter-spacing:.08em; }.menu-scroll { flex:1; }.menu-group { padding:11px 10px 3px; }.menu-group p { margin:5px 10px 7px; color:#5f7d89; font-size:9px; font-weight:700; letter-spacing:.12em; text-transform:uppercase; }.menu-item { min-height:39px; margin:2px 0; padding:0 11px; border-radius:8px; color:#9eb5be; text-decoration:none; display:flex; align-items:center; gap:11px; font-size:12px; transition:.15s ease; }.menu-item:hover { color:white; background:rgba(255,255,255,.05); }.menu-item.active { color:#70e0d1; background:rgba(53,198,180,.13); box-shadow:inset 3px 0 #35c6b4; }.menu-item .el-icon { font-size:16px; }.sidebar-foot { margin:10px; padding:12px; border:1px solid rgba(255,255,255,.07); border-radius:9px; display:flex; align-items:center; gap:9px; }.sidebar-foot.compact { justify-content:center; }.health-dot { width:8px; height:8px; flex:0 0 auto; border-radius:50%; background:#42d993; box-shadow:0 0 0 4px rgba(66,217,147,.1); }.sidebar-foot b,.sidebar-foot small { display:block; white-space:nowrap; }.sidebar-foot b { color:#c7d7dc; font-size:10px; }.sidebar-foot small { margin-top:2px; color:#607e89; font-size:8px; }
</style>
