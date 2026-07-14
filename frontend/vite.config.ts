/**
 * Vite 构建配置
 * ====================================================================
 * 职责：
 *   1. 注册 Vue 单文件组件插件 + Element Plus 自动按需引入（unplugin）。
 *   2. 配置路径别名 @ -> src，简化 import。
 *   3. 配置 dev-server 反向代理：把 /api、/mcp 转发到后端 Spring Boot 服务。
 *
 * 跨域方案说明（重要）：
 *   后端 (application.yml) 只对 /mcp 端点放开 CORS，业务接口 /api/** 没有全局 CORS。
 *   如果前端直接用 http://localhost:8081 调 /api，会被浏览器跨域拦截。
 *   这里采用 dev-server 代理：前端代码里 baseURL 写 /api，由 Vite 转发到 8081，
 *   浏览器看到的是同源请求，不触发跨域 —— 零后端改动，符合“不污染后端”原则。
 *   生产部署时由 nginx 做同样的反向代理即可。
 * ====================================================================
 */
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import AutoImport from 'unplugin-auto-import/vite'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'
import { fileURLToPath, URL } from 'node:url'

export default defineConfig({
  plugins: [
    vue(),
    // Element Plus 的 Vue API 自动导入（如 ElMessage、ElMessageBox），无需手动 import。
    AutoImport({
      resolvers: [ElementPlusResolver()],
      // 额外把 vue / vue-router / pinia 的常用 API 纳入自动导入。
      imports: ['vue', 'vue-router', 'pinia'],
      dts: 'src/auto-imports.d.ts',
    }),
    // Element Plus 组件自动按需注册（<el-table> 等无需手动 import 和全局注册）。
    Components({
      resolvers: [ElementPlusResolver()],
      dts: 'src/components.d.ts',
    }),
  ],
  resolve: {
    alias: {
      // @ 指向 src 目录，import 时写 '@/api/request' 而非相对路径。
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    host: '0.0.0.0', // 允许局域网访问，方便在虚拟机/其它设备联调。
    port: 5173,
    // 反向代理：把前端发出的 /api、/mcp 请求转发到后端 Spring Boot 服务。
    proxy: {
      '/api': {
        target: 'http://localhost:8081',
        changeOrigin: true, // 改写 Host 头为 target，后端看到的来源是 localhost:8081
      },
      // MCP Streamable HTTP 端点（当前供未来 MCP 调试页面使用）。
      '/mcp': {
        target: 'http://localhost:8081',
        changeOrigin: true,
      },
    },
  },
  build: {
    outDir: 'dist',
    sourcemap: false,
    // 分包策略：第三方依赖单独打包，利于浏览器缓存。
    rollupOptions: {
      output: {
        manualChunks: {
          'vue-vendor': ['vue', 'vue-router', 'pinia'],
          'element-plus': ['element-plus'],
          'echarts': ['echarts', 'vue-echarts'],
        },
      },
    },
  },
})
