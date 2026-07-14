package com.example.aiagent.springai.workflow;

import com.example.aiagent.springai.workflow.dto.OrderRefundWorkflowRequest;
import com.example.aiagent.springai.workflow.dto.OrderRefundWorkflowResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 第七阶段 Workflow Orchestrator 对外入口。
 */
@RestController
@RequestMapping("/api/v2/workflow")
public class OrderRefundWorkflowController {

    private final OrderRefundWorkflowService workflowService;

    public OrderRefundWorkflowController(OrderRefundWorkflowService workflowService) {
        this.workflowService = workflowService;
    }

    /**
     * 启动订单退款工作流。
     *
     * 这个接口是"创建一次新的退款工作流运行实例"的 HTTP 入口。
     * 调用方把订单号、退款原因、用户诉求等初始上下文传进来后，
     * Controller 负责完成两件事：
     * 1. 让 Spring MVC 把 HTTP 请求体反序列化成 {@link OrderRefundWorkflowRequest}
     * 2. 把已经通过基础校验的请求交给 {@link OrderRefundWorkflowService} 做真正的业务编排
     *
     * 为什么这里故意保持很薄：
     * - Controller 层的职责是"接协议、转参数、回结果"，不应该内嵌工作流节点编排逻辑
     * - 真正的状态流转、checkpoint 恢复点创建、人工确认中断等细节应放在 Service
     * - 这样后续即使入口从 HTTP 换成消息队列 / 测试桩，工作流核心也不用重写
     *
     * 参数说明：
     * - {@code @RequestBody}：告诉 Spring 从请求体读取 JSON 并绑定到 request 对象
     * - {@code @Valid}：在进入业务层前先执行 DTO 上声明的校验规则，避免非法参数污染工作流状态
     *
     * 返回值说明：
     * - 返回的是当前这次工作流启动后的标准响应
     * - 可能是"已直接完成"，也可能是"执行到人工确认节点后暂停等待 confirm"
     *
     * @param request 启动退款工作流所需的初始输入参数
     * @return 工作流启动后的执行结果快照
     */
    @PostMapping("/order-refund")
    public OrderRefundWorkflowResponse start(@Valid @RequestBody OrderRefundWorkflowRequest request) {
        // 第 1 步：接收并使用 Spring 已完成绑定 + 校验的请求对象。
        // 走到这里说明：
        // - 请求体 JSON 已成功反序列化
        // - DTO 上的必填项、格式约束等基础校验已经通过
        //
        // Controller 不再重复做业务校验，避免和 Service 层出现重复校验逻辑。

        // 第 2 步：把"启动一次新工作流"这件事委托给工作流服务层。
        // 这里不直接写流程节点调用，是为了遵守典型分层原则：
        // - Controller 只暴露接口协议
        // - Service 负责工作流编排、状态推进、异常语义统一
        //
        // 这样做的直接收益是：
        // - 接口层更稳定，后续改工作流内部实现时不影响 API 入口
        // - Service 更容易单测，因为可以绕开 HTTP 直接调用
        return workflowService.start(request);
    }

    /**
     * 确认执行退款通知，并从 checkpoint 恢复工作流。
     *
     * 这个接口对应"人工确认后继续跑后半段流程"的场景。
     * 前面的 start 接口在某些节点不会一口气执行到底，而是会在需要人工确认的地方先暂停，
     * 同时生成一个 {@code pendingActionId}。前端 / 调用方确认允许继续后，再调用本接口。
     *
     * 这里的核心语义不是"重新开始一个新流程"，而是：
     * - 根据 pendingActionId 找到之前暂停的那次工作流上下文
     * - 把该人工动作标记为已确认
     * - 从之前保存的 checkpoint 位置继续向后执行
     *
     * 为什么路径参数只需要一个 ID：
     * - 因为恢复执行所需的上下文（工作流状态、节点位置、待确认动作信息）应该已持久化
     * - confirm 请求本身只承担"用户同意继续"这个确认信号，不重复提交整份业务数据
     *
     * @param pendingActionId 待确认动作主键，用于定位暂停中的工作流实例
     * @return 工作流恢复执行后的最新结果快照
     */
    @PostMapping("/order-refund/{pendingActionId}/confirm")
    public OrderRefundWorkflowResponse confirm(@PathVariable Long pendingActionId) {
        // 第 1 步：从 URL 路径中提取待确认动作 ID。
        // 例如 POST /api/v2/workflow/order-refund/123/confirm
        // Spring 会把路径里的 123 绑定到 pendingActionId。

        // 第 2 步：把"确认并恢复执行"交给 Service。
        // Controller 不关心 checkpoint 存在哪里、恢复后从哪个节点继续、
        // 是否需要更新 pending_action 状态，这些都属于业务编排层职责。
        //
        // 这里保持薄封装还有一个重要原因：
        // confirm 的本质是一个状态推进命令（command），
        // 状态机 / 工作流推进逻辑如果写在 Controller，会导致后续维护非常困难。
        return workflowService.confirm(pendingActionId);
    }
}
