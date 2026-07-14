<script setup lang="ts">
/**
 * 占位页
 * ----------------------------------------------------------------
 * 用于尚未实现的模块（知识库/RAG/工单/质检等）。
 * 通过路由 props 传入模块名和计划批次，告知用户开发进度。
 * ----------------------------------------------------------------
 */
defineProps<{
  /** 模块名 */
  moduleName: string
  /** 计划实现批次 */
  plannedStage: string
}>()
</script>

<template>
  <div class="page-container">
    <el-result icon="info" :title="moduleName" :sub-title="`计划在 ${plannedStage} 实现`">
      <template #extra>
        <el-button type="primary" @click="$router.push('/conversation')">前往会话工作台</el-button>
      </template>
    </el-result>
  </div>
</template>
