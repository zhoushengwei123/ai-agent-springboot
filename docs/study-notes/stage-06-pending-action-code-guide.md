# 人工确认机制代码阅读指南

更新时间: 2026-06-11

本文档的目的是: 告诉你应该按什么顺序读代码, 每个文件在做什么, 为什么要这样设计, 有什么好处.

---

## 1. 建议阅读顺序

不要从上到下一个文件一个文件读, 而是按"数据流"的顺序读:

```text
第一次阅读 (理解完整链路, 约半小时):

  1. 先读本文档的第 2 节 "完整链路全景图"          建立全局认知
  2. 读 AiTool.java 的 isActionTool() 和 buildConfirmMessage()    理解工具分类
  3. 读 SendNotificationTool.java 的 isActionTool() 和 buildConfirmMessage()   看动作型工具怎么实现
  4. 读 ToolCallingChatService.java 的第 10 步 (搜索 "第 10 步")  看拦截逻辑
  5. 读 PendingActionService.java 的 createPending() 方法         看创建待确认记录
  6. 读 PendingActionController.java 的 confirm() 方法            看确认接口
  7. 回到 PendingActionService.java 的 confirm() 方法             看真正执行工具

第二次阅读 (理解数据结构, 约 20 分钟):

  8. 读 mysql-schema.sql 的 pending_action 建表语句    看数据库设计
  9. 读 PendingActionEntity.java                       看字段含义
  10. 读 PendingActionResponse.java                    看 DTO 设计
  11. 读 PendingActionMapper.java                      看 Mapper 设计

第三次阅读 (理解 ChatResponse 扩展, 约 10 分钟):

  12. 读 ChatResponse.java 的 requiresConfirmation 和 pendingActionId 字段
```

---

## 2. 完整链路全景图

### 2.1 查询型工具链路 (和之前一样, 没有变化)

```text
用户: "现在几点了?"
  |
  v
ChatController.chatWithTools()
  |
  v
ToolCallingChatService.chatWithTools()
  |
  +-- 第 1-5 步: 组装消息, 请求模型
  |
  v
模型返回: tool_calls: [{name: "getCurrentTime", arguments: "{}"}]
  |
  v
ToolCallingChatService 第 10 步:
  tool.isActionTool() → false (查询型)
  |
  v
直接执行 getCurrentTimeTool.execute()
  |
  v
返回时间结果 → 第二次请求模型 → 最终回答
```

### 2.2 动作型工具链路 (新增)

```text
用户: "请给张三发短信通知订单已发货"
  |
  v
ChatController.chatWithTools()
  |
  v
ToolCallingChatService.chatWithTools()
  |
  +-- 第 1-5 步: 组装消息, 请求模型
  |
  v
模型返回: tool_calls: [{name: "sendNotification", arguments: "{...}"}]
  |
  v
ToolCallingChatService 第 10 步:
  tool.isActionTool() → true (动作型!)
  |
  v
不执行工具! 而是创建 pending_action:
  PendingActionService.createPending()
  |
  v
返回 ChatResponse:
  answer = "即将执行发送通知操作: ...请确认"
  requiresConfirmation = true
  pendingActionId = 3
  |
  v
用户看到确认提示, 决定是否确认
  |
  v
用户确认:
  POST /api/pending-actions/3/confirm
  |
  v
PendingActionController.confirm()
  |
  v
PendingActionService.confirm()
  +-- 1. 查出记录, 校验状态是 PENDING
  +-- 2. 标记为 CONFIRMED, 记录确认时间
  +-- 3. 解析 argumentsJson, 调用 ToolRegistry.execute()
  +-- 4. 成功 → EXECUTED + 写审计日志
  +-- 5. 失败 → FAILED + 写审计日志
  |
  v
返回执行结果给用户
```

---

## 3. 每个文件详解

### 3.1 AiTool.java — 工具接口的扩展

文件位置: `src/main/java/com/example/aiagent/tool/AiTool.java`

新增了两个 default 方法:

```java
default boolean isActionTool() { return false; }
default String buildConfirmMessage(JsonNode arguments) { ... }
```

**为什么要用 default 方法而不是抽象方法:**

如果改成抽象方法, 所有已经实现的工具类 (GetCurrentTimeTool, CalculateTool 等) 都必须加实现, 编译会报错.

用 default 方法, 老的工具类不用改任何代码, 默认就是"查询型". 只有动作型工具 (SendNotificationTool) 需要覆盖这两个方法.

**好处:** 对扩展开放, 对修改关闭 (开闭原则). 新增动作型工具时, 不影响已有的查询型工具.

**isActionTool() 的调用者:** ToolCallingChatService 在第 10 步里调用它来判断是直接执行还是拦截.

**buildConfirmMessage() 的调用者:** ToolCallingChatService 在创建 pending_action 前调用它, 生成确认提示文字.

### 3.2 SendNotificationTool.java — 动作型工具的标记

文件位置: `src/main/java/com/example/aiagent/tool/SendNotificationTool.java`

新增的关键方法:

```java
@Override
public boolean isActionTool() { return true; }

@Override
public String buildConfirmMessage(JsonNode arguments) {
    // 从 arguments 里读出 recipient、channel、message
    // 拼成人类可读的确认提示
}
```

**buildConfirmMessage 里为什么用 arguments.path("recipient").asText("xxx"):**

- arguments 是模型生成的参数, 由 ToolCallingChatService 传进来.
- `.path()` 不会抛异常, 字段不存在时返回默认值.
- 这里只是生成提示文字, 不做严格校验 (严格校验在 execute() 里).

**确认提示长什么样:**
```
即将执行发送通知操作：
  接收人：张三
  渠道：SMS
  内容：您的订单已发货
请确认是否执行？
```

### 3.3 ToolRegistry.java — 新增 getTool() 方法

文件位置: `src/main/java/com/example/aiagent/tool/ToolRegistry.java`

新增方法:

```java
public AiTool getTool(String toolName) {
    return toolMap.get(toolName);
}
```

**为什么需要这个方法:**

之前 ToolRegistry 只暴露了 `execute()` 方法, 调用者无法拿到工具对象.

现在 ToolCallingChatService 需要调用 `tool.isActionTool()` 来判断工具类型, 必须先拿到工具对象.

**为什么不直接把 toolMap 暴露出去:**

暴露 Map 会让调用者能修改注册表 (虽然 current Map 是不可变的, 但设计意图上不应该暴露内部数据结构). getTool() 方法明确表达了"查询"语义.

### 3.4 ToolCallingChatService.java — 核心拦截逻辑

文件位置: `src/main/java/com/example/aiagent/service/ToolCallingChatService.java`

改动集中在第 10 步. 建议搜索 "第 10 步" 直接跳到改动处.

原来的代码:

```java
for (JsonNode toolCall : toolCalls) {
    // 读取参数
    // 直接执行工具
    // 追加 tool 结果消息
}
```

改动后的代码:

```java
PendingActionEntity pendingAction = null;  // <-- 新增: 用来记录是否拦截了动作型工具

for (JsonNode toolCall : toolCalls) {
    // 读取参数

    // ========== 新增: 检查工具类型 ==========
    AiTool tool = toolRegistry.getTool(toolName);

    if (tool != null && tool.isActionTool()) {
        // 动作型: 创建 pending_action, 不执行, 跳出循环
        pendingAction = pendingActionService.createPending(...);
        break;  // <-- 关键: 不再继续处理后续工具
    }

    // 查询型: 直接执行 (和原来一样)
    String toolResult = executeToolWithAudit(...);
    messages.add(buildToolResultMessage(...));
}

// ========== 新增: 如果拦截了动作型工具, 直接返回 ==========
if (pendingAction != null) {
    // 保存确认提示作为 assistant 消息
    // 返回 ChatResponse(conversationId, confirmMessage, true, pendingActionId)
    return ...;
}

// 下面第 11-14 步和原来一样 (查询型工具走到这里)
```

**为什么 break 后直接 return:**

动作型工具被拦截后, 不需要"第二次请求模型". 因为此时不需要模型生成最终回答, 而是直接把确认提示返回给用户.

**pendingAction 变量的作用:**

它是一个标志位. 如果在 for 循环中被赋值了, 说明拦截了动作型工具. for 循环结束后, 通过 `if (pendingAction != null)` 判断是否走"返回确认提示"的分支.

**为什么不用布尔标志:**

用 `PendingActionEntity pendingAction = null` 同时充当了标志和数据容器:
- null → 没拦截
- 非 null → 拦截了, 而且直接就有 pending_action 的数据 (id, confirmMessage 等) 可以用来构造返回值.

### 3.5 ChatResponse.java — 响应扩展

文件位置: `src/main/java/com/example/aiagent/dto/ChatResponse.java`

新增两个字段:

```java
Boolean requiresConfirmation;  // 是否需要人工确认
Long pendingActionId;           // 待确认动作 ID
```

**为什么用 Boolean 而不是 boolean:**

boolean 是基本类型, 默认值是 false. 在 JSON 序列化时, false 会出现在响应里, 即使是普通回答也会有 `"requiresConfirmation": false`.

Boolean 是包装类型, 默认值是 null. 在 JSON 序列化时 (配合 Jackson 的默认配置), null 会被忽略. 所以普通回答的响应里不会出现这两个字段, 更干净.

**保留简化构造方法:**

```java
public ChatResponse(String conversationId, String answer) {
    this(conversationId, answer, null, null);
}
```

这样查询型工具和普通聊天的调用处不需要改, 只传两个参数就行.

### 3.6 PendingActionEntity.java — 数据库实体

文件位置: `src/main/java/com/example/aiagent/entity/PendingActionEntity.java`

**关键设计决策:**

1. **为什么 status 有 5 种状态而不是 3 种:**
   - 最简方案: PENDING / DONE / CANCELLED (3 种)
   - 当前方案: PENDING / CONFIRMED / EXECUTED / FAILED / CANCELLED (5 种)
   - 原因: 区分"用户确认了"和"执行成功了"很重要. 用户确认后, 工具执行可能失败. 如果合并成 DONE, 就无法区分这两种情况.

2. **为什么有 confirmedAt 和 executedAt 两个时间字段:**
   - confirmedAt: 用户点击"确认"的时间
   - executedAt: 后端真正执行完工具的时间
   - 这两个时间可能不同 (比如队列延迟、服务繁忙). 企业场景下, 审计需要精确知道每个环节的时间点.

3. **为什么 argumentsJson 保存的是字符串而不是解析后的对象:**
   - 审计需要: 保留模型当时传的原始参数, 方便排查"模型是不是传了错误的参数".
   - 简单可靠: 不需要在保存时做 JSON 解析, 减少出错可能.

### 3.7 PendingActionService.java — 核心业务逻辑

文件位置: `src/main/java/com/example/aiagent/service/PendingActionService.java`

**三个公开方法的关系:**

```text
createPending()     由 ToolCallingChatService 调用 (对话过程中)
confirm()           由 PendingActionController 调用 (用户确认时)
cancel()            由 PendingActionController 调用 (用户取消时)
getById()           由 PendingActionController 调用 (查询详情时)
```

**confirm() 方法的关键设计: 先更新为 CONFIRMED, 再执行工具.**

```java
// 先更新为 CONFIRMED
entity.setStatus(STATUS_CONFIRMED);
entity.setConfirmedAt(LocalDateTime.now());
pendingActionMapper.updateById(entity);

// 再执行工具
String result = toolRegistry.execute(entity.getToolName(), arguments);
```

为什么分两步:
- 如果先执行工具再更新状态, 执行过程中服务崩溃了, 数据库里 status 还是 PENDING.
- 用户再次确认时, 会重复执行工具.
- 先更新为 CONFIRMED, 即使执行时崩溃, 状态已经是 CONFIRMED + executedAt 为 null,
  可以通过定时任务扫描这类记录进行重试或人工处理.

**confirm() 里执行失败为什么不抛异常:**

```java
catch (Exception e) {
    entity.setStatus(STATUS_FAILED);
    // ...
    // 不抛异常, 而是把 FAILED 状态返回给调用方
}
```

原因: 用户已经确认了, 工具执行失败是一个业务结果, 不是系统异常.
Controller 会把 FAILED 状态和 errorMessage 返回给用户, 让用户知道"确认了但执行失败了".

### 3.8 PendingActionController.java — REST 接口

文件位置: `src/main/java/com/example/aiagent/controller/PendingActionController.java`

**为什么用 ResponseEntity 而不是直接返回对象:**

两种写法都可以:

```java
// 写法 1: 直接返回 (更简洁)
public PendingActionResponse confirm(@PathVariable Long id) {
    return toResponse(pendingActionService.confirm(id));
}

// 写法 2: 用 ResponseEntity (当前项目选择)
public ResponseEntity<PendingActionResponse> confirm(@PathVariable Long id) {
    return ResponseEntity.ok(toResponse(pendingActionService.confirm(id)));
}
```

用 ResponseEntity 的好处:
- 可以控制 HTTP 状态码 (虽然当前都是 200).
- 以后如果需要返回 201 Created (比如创建资源), 改起来更方便.
- 和 ChatController 里的风格保持一致.

**toResponse() 方法为什么是 private:**

这个方法只在当前 Controller 里用. 如果以后有多个 Controller 需要 Entity→DTO 转换,
可以提取到一个 PendingActionConverter 工具类里. 当前只有一个 Controller, 放在 private 方法就够了.

### 3.9 PendingActionMapper.java — 数据访问层

文件位置: `src/main/java/com/example/aiagent/mapper/PendingActionMapper.java`

这个接口是空的, 但它已经提供了所有需要的数据库操作方法.

**MyBatis-Plus 自动提供的方法:**

| 方法 | 用途 | 在哪里被调用 |
|------|------|-------------|
| `insert(entity)` | 插入新记录 | PendingActionService.createPending() |
| `selectById(id)` | 根据 ID 查询 | PendingActionService.getByIdOrThrow() |
| `updateById(entity)` | 根据 ID 更新 | PendingActionService.confirm() / cancel() |

**为什么不需要 delete:**

待确认动作不应该被物理删除. 即使取消或失败了, 也要保留记录用于审计.
这是企业系统的常见做法: 数据只增不改不删 (变更通过状态字段标记).

---

## 4. 设计决策总结

### 4.1 为什么把 isActionTool() 放在 AiTool 接口上

而不是放在 ToolRegistry 里维护一个 "动作型工具名单":

```java
// 方案 A: 工具自己声明 (当前方案, ✅ 推荐)
public interface AiTool {
    default boolean isActionTool() { return false; }
}

// 方案 B: Registry 维护名单 (❌ 不推荐)
public class ToolRegistry {
    private Set<String> actionToolNames = Set.of("sendNotification", ...);
    public boolean isActionTool(String name) { return actionToolNames.contains(name); }
}
```

方案 A 的好处:
- 工具的类型由工具自己决定, 符合"信息专家"原则.
- 新增动作型工具时, 只需要在新工具类里覆盖 isActionTool(), 不需要改 Registry.
- 不会遗漏: 如果忘了在 Registry 里注册, 编译不会报错, 运行时才发现.

### 4.2 为什么 pending_action 表需要外键关联 chat_session

```sql
CONSTRAINT fk_pending_action_session
    FOREIGN KEY (conversation_id)
    REFERENCES chat_session (id)
```

- 数据完整性: 保证每条 pending_action 都属于一个真实存在的会话.
- 查询效率: 可以通过 conversation_id 直接查某次会话的所有待确认动作.
- 清理数据: 删除会话时可以级联删除相关记录 (如果需要).

### 4.3 为什么 ToolCallingChatService 拦截后不再请求模型

查询型工具的链路是: 执行工具 → 把结果发回模型 → 模型生成自然语言回答.

动作型工具的链路是: 拦截 → 返回确认提示 (不经过模型).

为什么:
- 确认提示已经由 buildConfirmMessage() 生成了人类可读的文字.
- 没必要再让模型"翻译"一遍, 浪费 token 和时间.
- 确认提示的准确性比模型的自然语言更可控.

### 4.4 为什么审计日志写在 confirm() 里而不是在工具执行后写

确认流程里, PendingActionService.confirm() 同时写了两条记录:
1. 更新 pending_action 的状态和结果
2. 调用 toolCallLogService 写审计日志

这样保证了"状态"和"日志"在同一个事务里, 要么一起成功, 要么一起失败.

---

## 5. 代码改动清单

以下是本次人工确认机制涉及的所有文件, 标注了"新增"还是"修改":

| 文件 | 类型 | 核心改动 |
|------|------|---------|
| `mysql-schema.sql` | 修改 | 新增 pending_action 建表语句 |
| `PendingActionEntity.java` | **新增** | 表实体, 每个字段有详细注释 |
| `PendingActionMapper.java` | **新增** | MyBatis-Plus Mapper, 继承 BaseMapper |
| `PendingActionService.java` | **新增** | 核心业务: createPending / confirm / cancel |
| `PendingActionController.java` | **新增** | REST 接口: 查询 / 确认 / 取消 |
| `PendingActionResponse.java` | **新增** | 响应 DTO (record) |
| `AiTool.java` | 修改 | 新增 isActionTool() + buildConfirmMessage() |
| `SendNotificationTool.java` | 修改 | 覆盖 isActionTool()=true + buildConfirmMessage() |
| `ToolRegistry.java` | 修改 | 新增 getTool() 方法 |
| `ToolCallingChatService.java` | 修改 | 第 10 步增加动作型工具拦截逻辑 |
| `ChatResponse.java` | 修改 | 新增 requiresConfirmation + pendingActionId 字段 |

---

## 6. 动手验证

阅读完代码后, 按以下步骤验证:

### 步骤 1: 触发动作型工具

```text
POST http://localhost:8081/api/chat/tools
Content-Type: application/json

{
  "message": "请用短信通知张三，他的订单已经发货了",
  "conversationId": null
}
```

预期:
- 返回 requiresConfirmation = true
- answer 包含 "即将执行发送通知操作"
- pendingActionId 有值 (比如 1)

### 步骤 2: 查询详情

```text
GET http://localhost:8081/api/pending-actions/1
```

预期:
- status = "PENDING"
- toolName = "sendNotification"
- argumentsJson 包含张三、SMS 等参数

### 步骤 3: 确认执行

```text
POST http://localhost:8081/api/pending-actions/1/confirm
```

预期:
- status = "EXECUTED"
- resultJson 包含 simulation: true
- confirmedAt 和 executedAt 都有值

### 步骤 4: 查审计日志

```text
GET http://localhost:8081/api/tool-call-logs?toolName=sendNotification&status=SUCCESS
```

预期:
- 能看到刚才确认执行的审计记录
- argumentsJson 和 resultJson 都有值

### 步骤 5: 验证查询型工具不受影响

```text
POST http://localhost:8081/api/chat/tools

{
  "message": "现在几点了？"
}
```

预期:
- requiresConfirmation = null (不出现)
- 直接返回时间回答
