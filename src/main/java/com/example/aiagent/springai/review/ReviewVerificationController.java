package com.example.aiagent.springai.review;

import com.example.aiagent.springai.review.dto.ReviewVerifyRequest;
import com.example.aiagent.springai.review.dto.ReviewVerifyResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 第八阶段 review 独立验收接口。
 *
 * <p>路径：{@code /api/v2/review/verify}
 *
 * <p>这个接口的价值不是“面向业务前端直接上线”，而是：
 * 1. 让第八阶段的规则门禁能单独在 Apifox 调试；
 * 2. 让你打断点时不需要每次都先走完整 RAG / Agent 主链路；
 * 3. 把“ReviewAdvisor 到底做了什么”拆成可观察的最小闭环。
 */
@RestController
@RequestMapping("/api/v2/review")
@RequiredArgsConstructor
public class ReviewVerificationController {

    private final ReviewVerificationService reviewVerificationService;

    /**
     * 直接验证一条候选答案是否能通过第八阶段门禁。
     */
    @PostMapping("/verify")
    public ReviewVerifyResponse verify(@Valid @RequestBody ReviewVerifyRequest request) {
        return reviewVerificationService.verify(request);
    }
}
