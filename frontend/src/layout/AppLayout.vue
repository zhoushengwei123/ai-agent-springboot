<script setup lang="ts">
/**
 * 全局布局容器
 * ----------------------------------------------------------------
 * 结构：左侧导航（AppSidebar，可折叠） + 右侧（顶部 AppHeader + 内容区 router-view）。
 * 内容区高度填满剩余空间并允许纵向滚动，业务页面无需自己处理整页高度。
 * ----------------------------------------------------------------
 */
import { computed, ref } from 'vue'
import { useRoute } from 'vue-router'
import AppSidebar from './AppSidebar.vue'
import AppHeader from './AppHeader.vue'

/** 侧边栏折叠状态 */
const collapsed = ref(false)
const route = useRoute()
/** 对话页使用沉浸式双栏布局，其它乘客页面仍保留全局导航。 */
const immersive = computed(() => route.name === 'PassengerChat' || route.name === 'PassengerThread')
</script>

<template>
  <el-container :class="['app-layout', { immersive }]">
    <el-aside v-if="!immersive" :width="collapsed ? '64px' : '220px'" class="app-aside">
      <AppSidebar :collapsed="collapsed" />
    </el-aside>
    <el-container>
      <el-header v-if="!immersive" class="app-header">
        <AppHeader :collapsed="collapsed" @toggle="collapsed = !collapsed" />
      </el-header>
      <el-main class="app-main">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<style scoped lang="scss">
.app-layout {
  height: 100%;
}
.app-aside {
  transition: width 0.2s ease;
  background: #092535;
  overflow: hidden;
}
.app-header {
  height: 62px;
  padding: 0;
  background: #fff;
  border-bottom: 1px solid #e4e7ed;
}
.app-main {
  padding: 0;
  background: #f5f7fa;
  overflow: auto;
}
.immersive .app-main {
  height: 100vh;
}
</style>
