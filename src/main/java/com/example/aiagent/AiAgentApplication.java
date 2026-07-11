package com.example.aiagent;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 应用入口。
 *
 * 第五阶段：单一 PostgreSQL 数据库（业务表 + pgvector 向量表都在 PG）。
 * @MapperScan 扫描两个包：
 *   com.example.aiagent.mapper          学习阶段业务表 Mapper（chat_session / tool_call_log 等）
 *   com.example.aiagent.pgmapper        学习阶段知识库 Mapper（knowledge_document / knowledge_chunk）
 *   com.example.aiagent.customer.mapper 产品化客服平台 Mapper（cs_tenant / cs_customer / cs_conversation 等）
 *   com.example.aiagent.customer.rag.mapper 产品化客服知识库 Mapper（cs_knowledge_* / cs_message_citation）
 *   com.example.aiagent.customer.retail.mapper 产品化电商售后 Mapper（cs_retail_*）
 *   com.example.aiagent.customer.ticket.mapper 产品化工单分流 Mapper（cs_ticket_event / assignment / sla / routing）
 *   com.example.aiagent.customer.approval.mapper 阶段 5.6 审批 Mapper（cs_business_action / cs_pending_action / cs_action_audit）
 * 它们共用同一个 DataSource（PG），通过 @MapperScan 一次扫描即可。
 *
 * <p><b>阶段 K 新增：@EnableScheduling</b>（项目首个 @Scheduled 先例）。</p>
 *
 * <p>理由：阶段 K 引入 Kafka Polling Publisher，需要周期扫描 outbox 表投递到 Kafka。
 * 这是事务性 Outbox 模式的硬需求——必须有"周期触发源"，@Scheduled 是最直接的选择。
 * 多实例重复执行的风险由 outbox.markPublished 的条件 update（WHERE kafka_published_at IS NULL）兜底。</p>
 *
 * <p>项目原架构刻意避免 @Scheduled（见 MemoryGovernanceService 注释：
 * "避免线程池配置复杂度，多实例时人工可控"）。阶段 K 是经过权衡后的破例：
 * Polling Publisher 的价值远大于 @Scheduled 引入的复杂度，且失败兜底机制已就位。
 * 未来如果觉得 @Scheduled 不可控，可以去掉这个注解，改用 K8s CronJob 周期 POST /embedding-outbox/run。</p>
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
@MapperScan(basePackages = {
        "com.example.aiagent.mapper",
        "com.example.aiagent.pgmapper",
        "com.example.aiagent.customer.mapper",
        "com.example.aiagent.customer.rag.mapper",
        "com.example.aiagent.customer.retail.mapper",
        "com.example.aiagent.customer.ticket.mapper",
        // 阶段 5.6 新增：审批/待审批动作 Mapper（cs_business_action/cs_pending_action/cs_action_audit）。
        "com.example.aiagent.customer.approval.mapper",
        // 阶段 6 新增：客服 Copilot Mapper（cs_copilot_suggestion/feedback/similar_ticket_match/conversation_summary）。
        "com.example.aiagent.customer.copilot.mapper",
        // 阶段 B 新增：客户记忆 Mapper（cs_conversation_memory 从 copilot 迁来 + cs_customer_memory_event）。
        "com.example.aiagent.customer.memory.mapper",
        // 阶段 I 新增：记忆评测 Mapper（cs_memory_eval_dataset/item/run）。
        "com.example.aiagent.customer.memory.eval.mapper",
        // 阶段 7 新增：投诉与舆情升级 Mapper（cs_risk_event/complaint_case/risk_rule/risk_escalation）。
        "com.example.aiagent.customer.risk.mapper",
        // 阶段 8 新增：预约/改约/取消 Mapper（cs_appointment_service/slot/booking/change_log）。
        "com.example.aiagent.customer.appointment.mapper",
        // 阶段 12 新增：主动服务提醒 Mapper（cs_proactive_rule/event + cs_notification_task/log）。
        "com.example.aiagent.customer.proactive.mapper",
        // 阶段 13 新增：质检与绩效 Mapper（cs_quality_check_run/item/rule + cs_agent_performance_daily + cs_knowledge_gap）。
        "com.example.aiagent.customer.quality.mapper",
        // AgentGraph Eval 新增：chatWithGraph 全链路评估 Mapper（dataset/item/run/result/trace_event）。
        "com.example.aiagent.customer.agent.eval.mapper"
})
public class AiAgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(AiAgentApplication.class, args);
    }
}
