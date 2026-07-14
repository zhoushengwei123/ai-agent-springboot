# 客服 Agent 长期记忆 PII 脱敏代码阅读指南（阶段 G）

> 配套总结文档：`stage-cs-memory-g-summary.md`  
> 阅读对象：熟悉 Spring / MyBatis-Plus，但第一次接触“长期记忆 PII 治理”的工程师

---

## 1. 阅读前整体认知

阶段 G 的主线是：

```text
公开写入方法
  -> CustomerAgentEventMemoryService.insertEvent()
  -> MemoryPiiSanitizer.sanitize()
  -> 写入脱敏后的 content/contentJson/piiLevel/expiresAt
  -> 用脱敏后的 content 生成 embedding
  -> 到期后 MemoryGovernanceService.purgeExpiredHighPii() 物理删除
```

它不改 Agent 图、不改召回排序、不改治理权限。

本阶段只补一个关键合规原则：

```text
高敏 PII 不允许以明文进入长期记忆库和向量索引。
```

---

## 2. 基础知识

### 2.1 什么是 PII

PII 是 Personally Identifiable Information，能直接或间接识别个人身份的信息。

本阶段规则版识别四类：

```text
手机号
身份证号
银行卡号
详细地址
```

### 2.2 masked 和 hash 的区别

```text
masked：
  给人读、给模型读，例如 138****5678。

hash：
  给系统比对，例如同一个手机号是否重复出现。
  hash 不能反推出原文，但可以证明“同值出现过”。
```

所以本项目采取：

```text
content：保存 masked
contentJson：保存 masked + sha256 + piiTypes
```

### 2.3 为什么 embedding 前必须脱敏

如果先生成 embedding，再脱敏文本，向量里仍可能包含明文语义痕迹。

正确顺序是：

```text
raw content
  -> sanitize
  -> sanitized content
  -> insert DB
  -> generate embedding
```

---

## 3. 按执行顺序逐文件精读

## 文件 1：`MemoryPiiSanitizer`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/service/MemoryPiiSanitizer.java
```

### 代码块 1：类职责

```java
@Service
public class MemoryPiiSanitizer {
    public static final String PII_LOW = "LOW";
    public static final String PII_HIGH = "HIGH";
}
```

### 逐块讲解

```text
@Service：
  交给 Spring 管理，CustomerAgentEventMemoryService 通过构造器注入。

PII_LOW：
  没有命中高敏 PII 时沿用原有 LOW，避免影响旧逻辑。

PII_HIGH：
  命中手机号、身份证、银行卡、地址时标记 HIGH。
```

### 代码块 2：HIGH PII 保留时间

```java
private static final int HIGH_PII_RETENTION_DAYS = 30;
```

### 逐块讲解

```text
第一版写死 30 天：
  简单、可测试、能让 purgeExpiredHighPii 端到端跑通。

后续可配置化：
  按租户、法规地区、PII 类型设置不同保留期。
```

### 代码块 3：识别规则

```java
private static final Pattern PHONE_PATTERN =
        Pattern.compile("(?<!\\d)(?:\\+?86[- ]?)?1[3-9]\\d{9}(?!\\d)");

private static final Pattern ID_CARD_PATTERN =
        Pattern.compile("(?<!\\d)\\d{6}(?:18|19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}[\\dXx](?!\\d)");

private static final Pattern BANK_CARD_PATTERN =
        Pattern.compile("(?<!\\d)(?:\\d[ -]?){13,19}(?!\\d)");
```

### 逐块讲解

```text
PHONE_PATTERN：
  识别中国大陆手机号，支持可选 +86/86。

ID_CARD_PATTERN：
  识别 18 位身份证，并做基本生日位约束。

BANK_CARD_PATTERN：
  识别 13-19 位银行卡号，允许空格/短横。

为什么银行卡在身份证后处理：
  身份证也是 18 位数字+X，如果先按银行卡处理容易误伤。
```

### 代码块 4：sanitize 主流程

```java
public SanitizedMemory sanitize(String content, Map<String, Object> contentJson, LocalDateTime now) {
    List<PiiFinding> findings = new ArrayList<>();

    SanitizedText sanitizedContent = sanitizeText(content == null ? "" : content, "content", findings);
    Map<String, Object> sanitizedJson = sanitizeJsonMap(contentJson, "contentJson", findings);

    String piiLevel = findings.isEmpty() ? PII_LOW : PII_HIGH;
    LocalDateTime expiresAt = PII_HIGH.equals(piiLevel) ? now.plusDays(HIGH_PII_RETENTION_DAYS) : null;

    if (!findings.isEmpty()) {
        Map<String, Object> piiSummary = new LinkedHashMap<>();
        piiSummary.put("level", piiLevel);
        piiSummary.put("retentionDays", HIGH_PII_RETENTION_DAYS);
        piiSummary.put("expiresAt", expiresAt.toString());
        piiSummary.put("findings", findings.stream().map(this::findingToMap).toList());
        sanitizedJson.put("_pii", piiSummary);
    }

    return new SanitizedMemory(sanitizedContent.value(), sanitizedJson, piiLevel, expiresAt, List.copyOf(findings));
}
```

### 逐行讲解

```text
findings：
  保存命中摘要，不保存 raw 明文。

sanitizeText：
  清洗自然语言 content。

sanitizeJsonMap：
  递归清洗 contentJson。

piiLevel：
  有命中就是 HIGH；无命中就是 LOW。

expiresAt：
  HIGH PII 强制 now+30 天；LOW 为 null。

_pii：
  给治理面板和排查使用，说明为什么这条记忆是 HIGH。
```

### 代码块 5：contentJson 敏感字段处理

```java
String typeByKey = sensitiveTypeByKey(key);
if (typeByKey != null) {
    return sensitiveJsonValue(String.valueOf(value), typeByKey, path, findings);
}
```

### 逐块讲解

```text
为什么先看 key：
  有些值格式不标准，正则不一定命中。
  但字段名叫 phone/address/idCard/bankCardNo，本身已经说明这是敏感字段。

处理结果：
  不保留原始 value，只保留 masked、sha256、piiTypes。
```

示例：

```json
{
  "phone": {
    "masked": "138****5678",
    "sha256": "...",
    "piiTypes": ["PHONE"]
  }
}
```

### 代码块 6：地址识别为什么保守

```java
private static final Pattern ADDRESS_PATTERN =
        Pattern.compile("((?:收货地址|详细地址|联系地址|地址|住址)[：:=为是\\s]*)([...]{8,})");
```

### 逐块讲解

```text
地址不像手机号/身份证有强格式。

所以第一版只识别带显式前缀的文本：
  地址：
  住址：
  收货地址：
  详细地址：

好处：
  误判少。

代价：
  没有前缀的地址可能漏判，后续可接 NER/DLP 增强。
```

---

## 文件 2：`CustomerAgentEventMemoryService`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/service/CustomerAgentEventMemoryService.java
```

### 代码块 1：注入脱敏器

```java
private final MemoryPiiSanitizer memoryPiiSanitizer;
```

### 逐块讲解

```text
所有公开写入方法最终都会走 insertEvent。
因此只要在 insertEvent 里统一调用 memoryPiiSanitizer，
四类事件写入点都会自动获得 PII 保护。
```

### 代码块 2：insertEvent 写入前脱敏

```java
LocalDateTime now = LocalDateTime.now();
MemoryPiiSanitizer.SanitizedMemory sanitizedMemory =
        memoryPiiSanitizer.sanitize(content, contentJson, now);
```

### 逐块讲解

```text
为什么是第 0 步：
  必须发生在 insert 和 embedding 之前。

为什么传 now：
  createdAt 和 expiresAt 使用同一时间基准，测试和排查更稳定。
```

### 代码块 3：实体字段写入

```java
entity.setContent(sanitizedMemory.content());
entity.setContentJson(toJson(sanitizedMemory.contentJson()));
entity.setPiiLevel(sanitizedMemory.piiLevel());
entity.setExpiresAt(sanitizedMemory.expiresAt());
```

### 逐行讲解

```text
setContent：
  写脱敏后的自然语言，不写原始 content。

setContentJson：
  写脱敏后的结构化 JSON，敏感字段只保留 masked/hash。

setPiiLevel：
  LOW/HIGH 由脱敏器决定，不再硬编码 LOW。

setExpiresAt：
  HIGH PII 有过期时间；LOW 为 null。
```

### 代码块 4：Stage H 后 outbox 使用脱敏 content

```java
boolean enqueued = memoryEmbeddingOutboxService.enqueue(...);
// Stage H worker 后续从 event.content 读取的也是 sanitizedMemory.content()
```

### 逐块讲解

```text
这是本阶段最关键的安全点。

如果 outbox 投递前没有先 sanitize：
  数据库 content 可能有明文；
  worker 后续读取 event.content 生成向量时也会把明文写入向量索引。

先写 sanitized content：
  prompt、数据库、embedding 三者保持一致，都不含高敏明文。
```

---

## 文件 3：`CsCustomerMemoryEventEntity`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/entity/CsCustomerMemoryEventEntity.java
```

### 关键字段

```java
private String piiLevel;
private LocalDateTime expiresAt;
```

### 逐块讲解

```text
piiLevel：
  LOW/MEDIUM/HIGH。当前阶段命中四类高敏就写 HIGH。

expiresAt：
  HIGH PII 必填，供 purgeExpiredHighPii 做到期物理清理。
```

和其它文件的关系：

```text
MemoryPiiSanitizer 计算 piiLevel/expiresAt；
CustomerAgentEventMemoryService 写字段；
MemoryGovernanceService 按字段删除过期 HIGH PII。
```

---

## 文件 4：`MemoryGovernanceService`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/service/MemoryGovernanceService.java
```

### 代码块 1：过期 HIGH PII 清理

```java
public int purgeExpiredHighPii(Long tenantId) {
    int count = eventMapper.delete(new LambdaQueryWrapper<CsCustomerMemoryEventEntity>()
            .eq(CsCustomerMemoryEventEntity::getTenantId, tenantId)
            .eq(CsCustomerMemoryEventEntity::getPiiLevel, PII_HIGH)
            .isNotNull(CsCustomerMemoryEventEntity::getExpiresAt)
            .lt(CsCustomerMemoryEventEntity::getExpiresAt, LocalDateTime.now()));
    log.info("HIGH PII 过期清理：tenantId={}, count={}", tenantId, count);
    return count;
}
```

### 逐行讲解

```text
tenantId：
  多租户边界，不能清理别的租户。

piiLevel=HIGH：
  只清高敏 PII，不影响普通长期记忆。

expiresAt IS NOT NULL：
  防止没有过期策略的数据被误删。

expiresAt < now：
  只删已过期，不删仍在保留期内的数据。

delete：
  HIGH PII 到期是物理删除，不是 archived_at 软归档。
```

### 代码块 2：治理列表返回 expiresAt

```java
item.put("piiLevel", e.getPiiLevel());
item.put("expiresAt", e.getExpiresAt());
```

### 逐块讲解

```text
治理面板需要看到：
  这条是不是 HIGH
  什么时候过期

否则无法人工判断清理策略是否正确。
```

---

## 文件 5：`docs/sql/customer-service-schema.sql`

位置：

```text
docs/sql/customer-service-schema.sql
```

### 关键代码块

```sql
CREATE INDEX IF NOT EXISTS idx_cs_mem_event_tenant_pii_expires
    ON cs_customer_memory_event(tenant_id, pii_level, expires_at)
    WHERE expires_at IS NOT NULL;
```

### 逐块讲解

```text
tenant_id：
  每个租户单独治理。

pii_level：
  快速定位 HIGH。

expires_at：
  快速判断到期范围。

WHERE expires_at IS NOT NULL：
  局部索引，只索引有过期时间的记录，减少索引体积。
```

---

## 文件 6：`MemoryPiiSanitizerTest`

位置：

```text
src/test/java/com/example/aiagent/customer/memory/service/MemoryPiiSanitizerTest.java
```

### 代码块 1：HIGH PII 测试

```java
MemoryPiiSanitizer.SanitizedMemory result = sanitizer.sanitize(
        "客户手机号 13812345678，地址：北京市朝阳区望京街道100号1单元101室。",
        contentJson,
        now);

assertEquals(MemoryPiiSanitizer.PII_HIGH, result.piiLevel());
assertEquals(now.plusDays(30), result.expiresAt());
assertFalse(result.content().contains("13812345678"));
```

### 逐块讲解

```text
构造真实高敏样本：
  手机号、身份证、银行卡、地址。

断言 piiLevel：
  必须是 HIGH。

断言 expiresAt：
  必须是 now+30 天。

断言不含明文：
  content 和 contentJson 都不能出现原始敏感值。
```

### 代码块 2：业务编号不误判

```java
contentJson.put("orderNo", "RO-000001");
contentJson.put("ticketNo", "TK-20260704-001");

assertEquals(MemoryPiiSanitizer.PII_LOW, result.piiLevel());
assertNull(result.expiresAt());
```

### 逐块讲解

```text
订单号、工单号是客服业务必要信息。
它们不是本阶段定义的 HIGH PII，不能误判后 30 天删除。
```

---

## 4. 阶段总流程图

```text
BusinessActionExecutor / AgentGraph 工具节点
  |
  v
CustomerAgentEventMemoryService.recordXxx()
  |
  v
insertEvent(raw content, raw contentJson)
  |
  v
MemoryPiiSanitizer.sanitize()
  |
  |-- content: raw -> masked
  |-- contentJson: raw sensitive values -> masked/hash
  |-- piiLevel: LOW/HIGH
  |-- expiresAt: HIGH -> now+30d
  v
eventMapper.insert(cs_customer_memory_event)
  |
  v
MemoryEmbeddingOutboxService.enqueue()
  |
  v
Stage H worker 使用 sanitized content 生成 embedding
  |
  v
后续治理：
CustomerMemoryController.purge-high-pii
  -> MemoryGovernanceAuditService 权限/审计
  -> MemoryGovernanceService.purgeExpiredHighPii()
  -> DELETE expired HIGH PII
```

---

## 5. 阅读完成自测题（带答案）

### 1. 为什么 PII 脱敏必须发生在 insertEvent 的最前面？

答案：因为后面会执行数据库 insert 和 embedding 生成。如果先写库或先生成向量，明文 PII 已经进入持久化系统，后置清理不完整。

### 2. content 和 contentJson 的脱敏策略有什么不同？

答案：content 保存给人和模型读的 masked 文本；contentJson 保存结构化 masked/hash/piiTypes，便于审计和比对，但不保留 raw。

### 3. 为什么 HIGH PII 要写 expiresAt？

答案：没有过期时间就无法自动判断什么时候物理清理。expiresAt 是 purgeExpiredHighPii 的核心条件。

### 4. 为什么订单号不标 HIGH？

答案：订单号是业务追溯必要信息，不属于本阶段定义的手机号/身份证/银行卡/详细地址这类高敏 PII。误判会导致有价值记忆被过早删除。

### 5. 为什么 purgeExpiredHighPii 是物理删除，不是归档？

答案：HIGH PII 到期是合规删除要求。归档只是从召回池排除，数据仍在库里，不满足删除语义。

### 6. 为什么地址识别规则比较保守？

答案：地址是自由文本，误判风险高。第一版只识别带“地址/住址/收货地址”等前缀的文本，后续可接 NER/DLP 增强召回率。

### 7. 为什么 contentJson 里的敏感 key 即使格式不标准也要脱敏？

答案：字段名如 phone/address/idCard 已经暴露了敏感语义，即使值没命中正则，也不能按普通字段保存。

### 8. 为什么给 HIGH PII 清理加局部索引？

答案：清理只关心有 expiresAt 的 HIGH PII。局部索引能覆盖查询条件，又比全量索引小。
