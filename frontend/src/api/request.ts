/**
 * Axios 实例与全局拦截器
 * ====================================================================
 * 这是前端访问后端所有 HTTP 接口的统一入口。
 *
 * 设计要点：
 *   1. baseURL 用 /api（相对路径）。开发期由 Vite dev-server 代理到
 *      http://localhost:8081；生产期由 nginx 反向代理。前端代码不写死后端地址。
 *   2. 请求拦截器：注入租户头（预留），目前保持简单。
 *   3. 响应拦截器：
 *        - 2xx：后端成功时直接返回业务对象（无统一壳），所以直接 return res.data。
 *        - 非 2xx：后端返回 ErrorResponse {timestamp,status,error,message}，
 *          统一用 ElMessage 弹出 message，并 reject 一个带业务信息的错误。
 *   4. 超时统一 180s（本地模型推理、RAG 检索、AgentGraph 多节点执行都可能较慢）。
 *
 * 后端响应结构特点（已和后端代码核对）：
 *   - 成功响应无统一包装（没有 code/data/success 字段），直接是 DTO 本体。
 *   - 失败响应固定为 ErrorResponse 四字段。
 *   - 这导致成功与失败的响应结构不对称，前端必须在拦截器里分别处理。
 * ====================================================================
 */
import axios, { type AxiosInstance, type AxiosRequestConfig, type InternalAxiosRequestConfig } from 'axios'
import { ElMessage } from 'element-plus'
import type { ErrorResponse } from '@/types/common'

/** 是否在后端错误响应体里（ErrorResponse 结构）。用类型守卫收敛 unknown。 */
function isErrorResponse(data: unknown): data is ErrorResponse {
  return (
    typeof data === 'object' &&
    data !== null &&
    'status' in data &&
    'message' in data
  )
}

const service: AxiosInstance = axios.create({
  baseURL: import.meta.env.VITE_API_BASE_URL || '/api',
  timeout: 180000,
  headers: {
    'Content-Type': 'application/json',
  },
})

/* ----------------------------- 请求拦截器 ----------------------------- */
service.interceptors.request.use(
  (config: InternalAxiosRequestConfig) => {
    // 预留：后续接入登录态后，可在此注入 Authorization 头。
    // 当前多租户场景下，tenantId 由各业务接口的 body/query 显式传递（后端强校验）。
    return config
  },
  (error) => Promise.reject(error),
)

/* ----------------------------- 响应拦截器 ----------------------------- */
service.interceptors.response.use(
  /**
   * 成功响应（HTTP 2xx）。
   * 后端成功时直接返回业务对象，所以剥掉 axios 包装，直接给业务层 data。
   */
  (response) => response.data,

  /**
   * 失败响应（HTTP 非 2xx 或网络错误）。
   * 后端失败时返回 ErrorResponse，统一弹出 message 并 reject。
   */
  (error) => {
    // 优先取后端 ErrorResponse.message（业务可读的错误说明）。
    const respData = error?.response?.data
    let displayMessage = '请求失败，请稍后重试'

    if (isErrorResponse(respData)) {
      // 后端走了 GlobalExceptionHandler，拿到结构化错误。
      displayMessage = respData.message || displayMessage
    } else if (error?.message) {
      // 网络错误、超时、后端未走标准异常处理的情况。
      if (error.code === 'ECONNABORTED') {
        displayMessage = '请求超时，请检查后端服务是否启动'
      } else if (error.message.includes('Network Error')) {
        displayMessage = '网络错误：无法连接后端服务（请确认 localhost:8081 已启动）'
      } else {
        displayMessage = error.message
      }
    }

    // 统一用 ElMessage 弹错（自动导入，无需 import）。
    // 只在非“主动取消请求”时弹窗，避免批量取消刷屏。
    if (!axios.isCancel(error)) {
      ElMessage({
        type: 'error',
        message: displayMessage,
        duration: 4000,
      })
    }

    return Promise.reject(error)
  },
)

/* ----------------------------- 业务层便捷方法 ----------------------------- */
/**
 * 包一层 request 函数，让业务层写起来像普通 async 函数，且带完整泛型推断。
 * 用法：
 *   request<User>({ url: '/v1/cs/foundation/...', method: 'get', params })
 */
export function request<T = unknown>(config: AxiosRequestConfig): Promise<T> {
  return service.request<unknown, T>(config)
}

export default service
