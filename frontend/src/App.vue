<script setup lang="ts">
/**
 * 根组件
 * ----------------------------------------------------------------
 * 只承载 <router-view>。全局布局由 AppLayout（路由父级）提供。
 * transition 提供路由切换的淡入淡出。
 */
</script>

<template>
  <router-view v-slot="{ Component }">
    <transition name="fade" mode="out-in">
      <component :is="Component" />
    </transition>
  </router-view>
</template>

<style scoped>
/* 路由切换淡入淡出 */
.fade-enter-active,
.fade-leave-active {
  transition: opacity 0.15s ease;
}
.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}
</style>
