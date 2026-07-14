/**
 * 后端通用响应类型
 * ====================================================================
 * 后端没有统一的成功响应包装类（没有 Result<T>/ApiResponse<T>）：
 *   - 成功：Controller 直接返回业务对象（DTO 本体）。
 *   - 失败：GlobalExceptionHandler 统一返回 ErrorResponse。
 * 所以前端 axios 响应拦截器在 2xx 时直接返回 res.data，
 * 在非 2xx 时拿到的是 ErrorResponse 结构。
 * ====================================================================
 */

/**
 * 后端分页响应包装。
 * 对应 com.example.aiagent.dto.PageResponse<T>。
 * 所有分页接口（customers/conversations/tickets）都用这个结构。
 */
export interface PageResponse<T> {
  /** 当前页码，从 1 开始 */
  pageNo: number
  /** 每页条数 */
  pageSize: number
  /** 总记录数 */
  total: number
  /** 当前页数据列表 */
  records: T[]
}

/**
 * 后端全局错误响应。
 * 对应 com.example.aiagent.dto.ErrorResponse (record)。
 * 由 GlobalExceptionHandler 产出，所有 4xx/5xx 都是这个结构。
 */
export interface ErrorResponse {
  /** 时间戳，格式 yyyy-MM-dd HH:mm:ss */
  timestamp: string
  /** HTTP 状态码数值，如 400 / 500 */
  status: number
  /** HTTP 原因短语，如 "Bad Request" */
  error: string
  /** 具体错误信息（前端展示给用户的就是这个） */
  message: string
}

/**
 * 分页查询通用参数。
 * 后端所有分页接口的 query 参数都是 pageNo + pageSize + 业务过滤条件。
 */
export interface PageQuery {
  pageNo?: number
  pageSize?: number
}
