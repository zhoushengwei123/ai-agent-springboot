package com.example.aiagent.customer.quality.controller;

import com.example.aiagent.customer.quality.dto.DailyReportResponse;
import com.example.aiagent.customer.quality.dto.KnowledgeGapResponse;
import com.example.aiagent.customer.quality.dto.PerformanceResponse;
import com.example.aiagent.customer.quality.dto.QualityCheckRequest;
import com.example.aiagent.customer.quality.dto.QualityCheckResponse;
import com.example.aiagent.customer.quality.service.QualityService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * 阶段 13 质检与客服绩效分析 HTTP 入口。
 *
 * <p>这个 Controller 对外暴露 {@code /api/v1/cs/quality/**}，
 * 提供质检扫描、绩效查询、知识缺口查询、主管日报 4 类接口。</p>
 *
 * <p>这是产品化主线的最后一个阶段——让平台具备运营分析能力。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/quality", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class QualityController {

    private final QualityService qualityService;

    /**
     * 执行质检扫描。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/quality/check</p>
     *
     * <p>body：</p>
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "runType": "DAILY",
     *   "days": 7
     * }
     * }</pre>
     */
    @PostMapping(value = "/check", consumes = MediaType.APPLICATION_JSON_VALUE)
    public QualityCheckResponse check(@Valid @RequestBody QualityCheckRequest request) {
        return qualityService.runQualityCheck(request);
    }

    /**
     * 查询客服绩效。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/quality/performance?tenantId=1&date=2026-07-02</p>
     *
     * <p>body：无</p>
     */
    @GetMapping("/performance")
    public List<PerformanceResponse> performance(@RequestParam("tenantId") Long tenantId,
                                                  @RequestParam(value = "date", required = false) String date) {
        LocalDate statDate = date == null ? null : LocalDate.parse(date);
        return qualityService.getPerformance(tenantId, statDate);
    }

    /**
     * 查询知识库缺口。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/quality/knowledge-gaps?tenantId=1</p>
     *
     * <p>body：无</p>
     */
    @GetMapping("/knowledge-gaps")
    public KnowledgeGapResponse knowledgeGaps(@RequestParam("tenantId") Long tenantId) {
        return qualityService.getKnowledgeGaps(tenantId);
    }

    /**
     * 生成主管日报。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/quality/daily-report?tenantId=1</p>
     *
     * <p>body：无</p>
     */
    @GetMapping("/daily-report")
    public DailyReportResponse dailyReport(@RequestParam("tenantId") Long tenantId) {
        return qualityService.generateDailyReport(tenantId);
    }
}
