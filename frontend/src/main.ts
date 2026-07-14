/**
 * 应用入口
 * ====================================================================
 * 职责：
 *   1. 创建 Vue 应用实例。
 *   2. 注册 Element Plus（图标需手动注册全量，组件由 unplugin 自动按需）。
 *   3. 注册 Pinia（含持久化插件）+ 路由。
 *   4. 注册 vue-echarts 全局组件，供仪表盘/未来指标页使用。
 *   5. 引入全局样式。
 * ====================================================================
 */
import { createApp } from 'vue'
import { createPinia } from 'pinia'
import piniaPluginPersistedstate from 'pinia-plugin-persistedstate'
import ElementPlus from 'element-plus'
import * as ElementPlusIconsVue from '@element-plus/icons-vue'
import 'element-plus/dist/index.css'
import ECharts from 'vue-echarts'
import 'echarts'

import App from './App.vue'
import router from './router'
import './styles/index.scss'

const app = createApp(App)

/* ----------------------------- Pinia ----------------------------- */
const pinia = createPinia()
// 持久化插件：让 store 可声明 persist 选项，自动同步到 localStorage。
pinia.use(piniaPluginPersistedstate)
app.use(pinia)

/* ----------------------------- 路由 ----------------------------- */
app.use(router)

/* ----------------------------- Element Plus ----------------------------- */
// 组件：unplugin 已做按需自动注册；这里再全量 use 一次，确保 ElMessage 等指令式 API 可用。
app.use(ElementPlus)
// 图标：全量注册为全局组件，模板里用 <el-icon><ChatDotRound/></el-icon> 即可。
for (const [key, component] of Object.entries(ElementPlusIconsVue)) {
  app.component(key, component)
}

/* ----------------------------- ECharts ----------------------------- */
// 全局注册 <v-chart> 组件，仪表盘和未来指标页直接用。
app.component('VChart', ECharts)

app.mount('#app')
