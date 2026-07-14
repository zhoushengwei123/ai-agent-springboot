<script setup lang="ts">
/**
 * 三工作域统一登录入口。
 * 当前只提供可明确识别的 Mock 登录，避免让开发预览误以为已完成 Keycloak 联调。
 */
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import type { WorkspaceRole } from '@/store/auth'
import { useAuthStore } from '@/store/auth'

const router = useRouter()
const authStore = useAuthStore()
const loading = ref(false)
const form = reactive({ role: 'tenant_admin' as WorkspaceRole, account: 'admin@demo.local', credential: '123456' })

async function submit(): Promise<void> {
  loading.value = true
  await new Promise((resolve) => window.setTimeout(resolve, 350))
  authStore.login(form.role)
  loading.value = false
  await router.replace(authStore.workspaceHome)
}
</script>

<template>
  <main class="login-page">
    <section class="brand-panel">
      <div class="brand-mark"><span>EA</span></div>
      <p class="eyebrow">ENTERPRISE AGENT CLOUD</p>
      <h1>让每一次出行服务<br />都可控、可追踪、可交付</h1>
      <p class="brand-copy">统一承载乘客问答、客服协同、知识治理和高风险动作审批。</p>
      <div class="capability-list">
        <div><i />LangGraph 可中断工作流</div>
        <div><i />RBAC + ABAC 权限隔离</div>
        <div><i />全链路 Token 与审计治理</div>
      </div>
      <div class="system-state"><span class="pulse" /> 演示环境 · 核心服务运行正常</div>
    </section>

    <section class="form-panel">
      <div class="login-card">
        <div class="mobile-brand"><span>EA</span> 企业智能体平台</div>
        <p class="eyebrow">安全访问</p>
        <h2>登录工作台</h2>
        <p class="hint">选择身份体验对应工作域；当前为 API Mock 模式。</p>

        <el-segmented v-model="form.role" :options="[
          { label: '乘客端', value: 'passenger' },
          { label: '客服端', value: 'customer_service' },
          { label: '管理端', value: 'tenant_admin' },
        ]" block />

        <el-form label-position="top" @submit.prevent="submit">
          <el-form-item :label="form.role === 'passenger' ? '手机号' : '账号'">
            <el-input v-model="form.account" size="large" :placeholder="form.role === 'passenger' ? '请输入手机号' : '请输入管理账号'" />
          </el-form-item>
          <el-form-item :label="form.role === 'passenger' ? '短信验证码' : '密码 / MFA'">
            <el-input v-model="form.credential" size="large" type="password" show-password />
          </el-form-item>
          <el-button class="submit" type="primary" size="large" :loading="loading" @click="submit">进入工作台</el-button>
        </el-form>
        <p class="security-note"><el-icon><Lock /></el-icon> 登录即表示同意安全与隐私策略。演示环境不会保存凭据。</p>
      </div>
    </section>
  </main>
</template>

<style scoped lang="scss">
.login-page { min-height: 100vh; display: grid; grid-template-columns: minmax(420px, 1.05fr) minmax(460px, .95fr); background: #f4f7fb; }
.brand-panel { position: relative; overflow: hidden; padding: clamp(48px, 7vw, 96px); color: white; display: flex; flex-direction: column; justify-content: center; background: radial-gradient(circle at 80% 12%, rgba(54, 198, 180, .3), transparent 25%), linear-gradient(145deg, #071a2d, #103f56 70%, #176f73); }
.brand-panel::after { content: ''; position: absolute; width: 420px; height: 420px; right: -190px; bottom: -190px; border: 1px solid rgba(255,255,255,.13); border-radius: 50%; box-shadow: 0 0 0 70px rgba(255,255,255,.03), 0 0 0 140px rgba(255,255,255,.025); }
.brand-mark, .mobile-brand span { width: 48px; height: 48px; display: grid; place-items: center; border-radius: 14px; background: #36c6b4; color: #052c35; font-weight: 900; letter-spacing: -.05em; }
.eyebrow { margin: 28px 0 12px; color: #36c6b4; font-size: 12px; font-weight: 800; letter-spacing: .16em; }
h1 { margin: 0; font-size: clamp(36px, 4vw, 58px); line-height: 1.16; letter-spacing: -.04em; }
.brand-copy { max-width: 560px; margin: 24px 0 34px; color: #c8d8df; font-size: 16px; line-height: 1.8; }
.capability-list { display: grid; gap: 14px; color: #e8f3f5; }
.capability-list div { display: flex; align-items: center; gap: 12px; }
.capability-list i { width: 8px; height: 8px; border-radius: 50%; background: #36c6b4; box-shadow: 0 0 0 5px rgba(54,198,180,.12); }
.system-state { margin-top: 54px; font-size: 12px; color: #a9bec7; display: flex; align-items: center; gap: 8px; }
.pulse { width: 8px; height: 8px; border-radius: 50%; background: #5ee3a1; box-shadow: 0 0 0 4px rgba(94,227,161,.12); }
.form-panel { display: grid; place-items: center; padding: 48px; }
.login-card { width: min(100%, 430px); padding: 44px; border: 1px solid #e5edf2; border-radius: 22px; background: rgba(255,255,255,.96); box-shadow: 0 24px 70px rgba(19,53,70,.09); }
.mobile-brand { display: none; align-items: center; gap: 10px; font-weight: 800; }
.mobile-brand span { width: 34px; height: 34px; border-radius: 9px; }
h2 { margin: 0; color: #112b3b; font-size: 30px; }
.hint { margin: 10px 0 26px; color: #71838e; line-height: 1.6; }
.el-segmented { margin-bottom: 26px; }
.submit { width: 100%; margin-top: 4px; --el-color-primary: #0f766e; }
.security-note { display: flex; justify-content: center; align-items: center; gap: 6px; margin: 20px 0 0; color: #90a0aa; font-size: 11px; }
@media (max-width: 860px) { .login-page { grid-template-columns: 1fr; } .brand-panel { display: none; } .form-panel { padding: 24px; } .login-card { padding: 30px 24px; } .mobile-brand { display: flex; } }
</style>
