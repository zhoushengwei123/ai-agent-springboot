package com.example.aiagent.exception;

import com.example.aiagent.dto.ErrorResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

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

        return buildResponse(HttpStatus.BAD_REQUEST, message);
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
