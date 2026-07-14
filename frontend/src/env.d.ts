/// <reference types="vite/client" />

/**
 * 环境变量与 .vue 模块的类型声明
 * ====================================================================
 * - 让 import.meta.env.VITE_XXX 有类型提示。
 * - 让 TS 能识别 .vue 文件（Vite 单文件组件）。
 * ====================================================================
 */

interface ImportMetaEnv {
  /** 应用标题 */
  readonly VITE_APP_TITLE: string
  /** API 基础路径（开发期 /api，由 Vite 代理） */
  readonly VITE_API_BASE_URL: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}

// 声明 .vue 模块，使 TS 能 import .vue 文件。
declare module '*.vue' {
  import type { DefineComponent } from 'vue'
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  const component: DefineComponent<{}, {}, any>
  export default component
}
