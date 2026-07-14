package com.example.aiagent.springai.multiagent;

import com.example.aiagent.springai.multiagent.dto.MultiAgentSupervisorRequest;
import com.example.aiagent.springai.multiagent.dto.MultiAgentSupervisorResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 第九阶段多 Agent 最小 supervisor 模式接口。
 *
 * <p>路径：`/api/v2/multi-agent/supervisor`
 *
 * <p>这个接口的定位不是“新业务主入口”，而是：
 * 1. 让第九阶段能在 Apifox 里直接观察 multi-agent trace；
 * 2. 方便打断点看 `Supervisor -> Worker -> Supervisor` 的决策回环；
 * 3. 让你能拿着真实代码解释“为什么很多业务其实不必上 Multi-Agent”。</p>
 */
@RestController
@RequestMapping("/api/v2/multi-agent")
@RequiredArgsConstructor
public class MultiAgentSupervisorController {

    private final MultiAgentSupervisorService multiAgentSupervisorService;

    /**
     * 启动第九阶段最小 supervisor 协作图。
     */
    @PostMapping(value = "/supervisor", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public MultiAgentSupervisorResponse run(@Valid @RequestBody MultiAgentSupervisorRequest request) {
        return multiAgentSupervisorService.run(request);
    }
}
