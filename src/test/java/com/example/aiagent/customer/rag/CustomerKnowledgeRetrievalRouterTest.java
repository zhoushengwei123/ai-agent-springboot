package com.example.aiagent.customer.rag;

import com.example.aiagent.customer.rag.config.CustomerRagRetrievalProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 多路召回路由测试：验证成本上限和业务编号不被改写的安全边界。 */
class CustomerKnowledgeRetrievalRouterTest {

    @Test
    void shouldAddBoundedVariantForAmbiguousRefundQuestion() {
        CustomerRagRetrievalProperties properties = properties();
        CustomerKnowledgeRetrievalRouter router = new CustomerKnowledgeRetrievalRouter(properties);

        CustomerKnowledgeRetrievalRouter.RetrievalRoutePlan plan = router.plan("退款多久到账");

        assertThat(plan.retrievalQueries()).containsExactly("退款多久到账", "退款到账时效");
        assertThat(plan.usesMultiQuery()).isTrue();
        assertThat(plan.usesExactRecall()).isFalse();
    }

    @Test
    void shouldKeepExactPolicyNumberUntouchedAndDisableVariantExpansion() {
        CustomerRagRetrievalProperties properties = properties();
        CustomerKnowledgeRetrievalRouter router = new CustomerKnowledgeRetrievalRouter(properties);

        CustomerKnowledgeRetrievalRouter.RetrievalRoutePlan plan = router.plan("AF-2026 退款多久到账");

        assertThat(plan.retrievalQueries()).containsExactly("AF-2026 退款多久到账");
        assertThat(plan.exactToken()).isEqualTo("AF-2026");
        assertThat(plan.usesExactRecall()).isTrue();
    }

    @Test
    void shouldNeverExceedConfiguredQueryBudget() {
        CustomerRagRetrievalProperties properties = properties();
        properties.setMultiQueryMaxQueries(2);
        CustomerKnowledgeRetrievalRouter router = new CustomerKnowledgeRetrievalRouter(properties);

        CustomerKnowledgeRetrievalRouter.RetrievalRoutePlan plan = router.plan("退货条件和发票怎么开");

        assertThat(plan.retrievalQueries()).hasSize(2);
        assertThat(plan.retrievalQueries().get(0)).isEqualTo("退货条件和发票怎么开");
    }

    private CustomerRagRetrievalProperties properties() {
        CustomerRagRetrievalProperties properties = new CustomerRagRetrievalProperties();
        properties.setMultiQueryEnabled(true);
        properties.setMultiQueryMaxQueries(3);
        properties.setMultiQueryMaxQuestionChars(80);
        return properties;
    }
}
