package com.example.aiagent.exception;

import com.example.aiagent.dto.ErrorResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;

/**
 * 全局异常处理器。
 *
 * 如果没有这个类，Controller 或 Service 抛出异常时，
 * Spring Boot 默认会返回一段比较通用的错误信息。
 *
 * 加上全局异常处理器后，我们可以统一返回固定格式：
 *
 * {
 *   "timestamp": "...",
 *   "status": 400,
 *   "error": "Bad Request",
 *   "message": "message 不能为空"
 * }
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 处理业务状态异常。
     *
     * @ExceptionHandler(IllegalStateException.class) 表示：
     * 只要 Controller 调用链中抛出 IllegalStateException，
     * 就由这个方法负责转换成 HTTP 响应。
     */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ErrorResponse> handleIllegalState(IllegalStateException exception) {
        // 业务异常通常是可预期问题，例如会话不存在、模型响应格式不对。
        // 这里用 warn，既能在 IDEA 和 logs/app.log 看到原因，又不会和系统级错误混在一起。
        log.warn("业务异常：{}", exception.getMessage(), exception);
        return buildResponse(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    /**
     * 处理非法参数异常。
     *
     * 当传入的资源 ID 不存在（如 pending_action id=999）时，
     * Service 会抛出 IllegalArgumentException。
     * 这类问题属于客户端请求错误，应该返回 400 而不是 500。
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorResponse> handleIllegalArgument(IllegalArgumentException exception) {
        log.warn("参数异常：{}", exception.getMessage());
        return buildResponse(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    /**
     * 处理参数校验异常。
     *
     * ChatRequest.message 上有 @NotBlank。
     * 如果请求体里 message 为空，Spring 会抛出 MethodArgumentNotValidException。
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException exception) {
        String message = exception.getBindingResult()
                .getFieldErrors()
                .stream()
                .findFirst()
                .map(error -> error.getDefaultMessage())
                .orElse("请求参数不合法");

        // 参数校验失败一般不需要完整堆栈，记录字段原因即可。
        log.warn("请求参数校验失败：{}", message);
        return buildResponse(HttpStatus.BAD_REQUEST, message);
    }

    /**
     * 处理带 HTTP 语义的业务异常。
     *
     * <p>调用时机：Service 明确知道应该返回哪个 HTTP 状态时，会抛出 {@link ResponseStatusException}。
     * 例如第四阶段电商售后中，订单不存在应该返回 404，申请金额超限应该返回 400。
     * 如果没有这个分支，这类异常会落入兜底 {@code Exception} 处理器，被错误地包装成 500。</p>
     *
     * @param exception Service 或 Controller 抛出的 ResponseStatusException，内部包含 HTTP 状态和业务原因。
     * @return 保留原始 HTTP 状态码的统一错误响应。
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorResponse> handleResponseStatus(ResponseStatusException exception) {
        // 第 1 步：从异常中读取 HTTP 状态码。
        // getStatusCode() 返回 HttpStatusCode；当前项目统一构造 ErrorResponse 需要 HttpStatus，
        // 因此通过 valueOf(value) 转回标准枚举。
        HttpStatus status = HttpStatus.valueOf(exception.getStatusCode().value());

        // 第 2 步：从异常中读取业务原因。
        // getReason() 是 Service 主动传入的用户可理解信息，例如“订单不存在或不属于当前租户”。
        String message = exception.getReason();

        // 第 3 步：按业务异常级别记录 warn 日志。
        // 这种异常是可预期的请求结果，不应该打印成 error 干扰真正系统故障排查。
        log.warn("HTTP 业务异常：status={}, message={}", status.value(), message);

        // 第 4 步：保留原始 HTTP 状态返回统一错误结构。
        // 这样 Apifox 能看到 404/400，前端也能按状态码做不同处理。
        return buildResponse(status, message);
    }

    /**
     * 兜底异常处理。
     *
     * 没有被上面两个方法处理的异常，会进入这里。
     * 学习阶段直接返回 exception.getMessage() 方便排查。
     * 生产环境不建议把所有异常细节直接返回给用户。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleException(Exception exception) {
        // 兜底异常必须打印完整堆栈。
        // 否则接口只返回 500 JSON，IDEA 控制台和 logs/app.log 都看不到真正根因。
        log.error("系统异常", exception);
        return buildResponse(HttpStatus.INTERNAL_SERVER_ERROR, exception.getMessage());
    }

    /**
     * 统一构造错误响应。
     *
     * ResponseEntity 可以同时控制：
     * 1. HTTP 状态码。
     * 2. 响应体 JSON。
     */
    private ResponseEntity<ErrorResponse> buildResponse(HttpStatus status, String message) {
        ErrorResponse response = new ErrorResponse(
                LocalDateTime.now(),
                status.value(),
                status.getReasonPhrase(),
                message
        );

        return ResponseEntity.status(status).body(response);
    }
}
