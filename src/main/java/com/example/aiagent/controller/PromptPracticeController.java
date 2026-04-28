package com.example.aiagent.controller;

import com.example.aiagent.dto.ContextQaRequest;
import com.example.aiagent.dto.ContextQaResponse;
import com.example.aiagent.dto.IntentAnalysisResponse;
import com.example.aiagent.dto.JsonPromptRequest;
import com.example.aiagent.dto.RawModelResponse;
import com.example.aiagent.service.ContextQaService;
import com.example.aiagent.service.StructuredOutputService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Prompt 工程练习接口。
 *
 * 这个 Controller 不负责普通聊天，而是专门用于学习：
 * 1. 如何让模型稳定输出 JSON。
 * 2. 如何在后端校验模型输出。
 * 3. 如何把模型输出转换成 Java 对象。
 */
@RestController
@RequestMapping("/api/prompt")
@RequiredArgsConstructor
public class PromptPracticeController {

    private final StructuredOutputService structuredOutputService;
    private final ContextQaService contextQaService;

    /**
     * 稳定输出 JSON 练习：用户意图识别。
     *
     * 请求地址：
     * POST http://localhost:8081/api/prompt/json/intent
     *
     * 请求体示例：
     * {
     *   "message": "帮我写一个 Spring Boot Controller 示例"
     * }
     *
     * 响应体示例：
     * {
     *   "intent": "CODE_HELP",
     *   "summary": "用户想要一个 Spring Boot Controller 代码示例",
     *   "needTool": false,
     *   "keywords": ["Spring Boot", "Controller", "示例"],
     *   "confidence": 0.95
     * }
     *
     * produces 指定 JSON + UTF-8，避免中文响应在部分终端中乱码。
     */
    @PostMapping(value = "/json/intent", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public IntentAnalysisResponse analyzeIntent(@Valid @RequestBody JsonPromptRequest request) {
        return structuredOutputService.analyzeIntent(request.message());
    }

    /**
     * 不稳定 JSON 输出示范接口。
     *
     * 请求地址：
     * POST http://localhost:8081/api/prompt/json/intent/loose
     *
     * 这个接口故意使用较弱的 Prompt：
     * 1. 不使用 response_format=json_object。
     * 2. temperature 更高。
     * 3. 约束更少。
     *
     * 目的不是给业务使用，而是让你观察模型可能出现的不稳定情况：
     * - 返回 Markdown 代码块。
     * - JSON 前后带解释文字。
     * - 字段缺失。
     * - 字段类型不对。
     * - intent 值不在后端允许范围内。
     */
    @PostMapping(value = "/json/intent/loose", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public RawModelResponse analyzeIntentLoose(@Valid @RequestBody JsonPromptRequest request) {
        return new RawModelResponse(structuredOutputService.analyzeIntentLoose(request.message()));
    }

    /**
     * 只根据资料回答练习接口。
     *
     * 请求地址：
     * POST http://localhost:8081/api/prompt/context/qa
     *
     * 请求体示例：
     * {
     *   "question": "员工每年有几天年假？"
     * }
     *
     * 这个接口模拟 RAG 的后半段：
     * 1. 后端准备 context。
     * 2. 把 context 和 question 放进 Prompt。
     * 3. 要求模型只能根据 context 回答。
     *
     * 当前 context 是写死的公司制度资料。
     * 后续进入 RAG 阶段后，context 会来自向量检索。
     */
    @PostMapping(value = "/context/qa", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public ContextQaResponse contextQa(@Valid @RequestBody ContextQaRequest request) {
        return contextQaService.answerByContext(request.question());
    }
}
