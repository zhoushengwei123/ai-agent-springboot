/**
 * 格式化工具函数
 * ====================================================================
 * 集中处理后端返回的“非 JS 原生格式”字段的展示。
 *   - 后端时间统一序列化为 yyyy-MM-dd HH:mm:ss（Asia/Shanghai 字符串）。
 *   - 手机号/邮箱后端已脱敏，前端只做兜底显示。
 * ====================================================================
 */

/**
 * 格式化时间字符串。
 * 后端返回的已经是 yyyy-MM-dd HH:mm:ss 字符串，前端一般只需原样显示；
 * 这里提供一个统一出口，方便未来切换为相对时间（如“3 分钟前”）。
 *
 * @param value 后端时间字符串，可能为 null/空
 * @param fallback 为空时的占位符
 */
export function formatDateTime(value: string | null | undefined, fallback = '—'): string {
  if (!value) return fallback
  return value
}

/**
 * 把 yyyy-MM-dd HH:mm:ss 截成只有日期 yyyy-MM-dd。
 * 用于列表里只关心日期的场景（如创建日期列）。
 */
export function formatDate(value: string | null | undefined, fallback = '—'): string {
  if (!value) return fallback
  return value.substring(0, 10)
}

/**
 * 把秒数转成“x 分 y 秒”这种可读耗时（用于展示检索耗时等）。
 */
export function formatDuration(ms: number | null | undefined): string {
  if (ms == null) return '—'
  if (ms < 1000) return `${ms} ms`
  return `${(ms / 1000).toFixed(2)} s`
}
