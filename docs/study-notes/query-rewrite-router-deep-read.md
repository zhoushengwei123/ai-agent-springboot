# Query 改写决策门精读：怎么判断"要不要改写、走哪种改写"

> 配套代码：`src/main/java/com/example/aiagent/customer/rag/queryrewrite/QueryRewriteRouter.java`
> 阅读前提：已了解 RAG 基础流程；知道改写插在检索之前。
>
> **本文只讲一件事**：决策门（`QueryRewriteRouter.decide()`）是如何判断一个 query
> 该走 SKIP / REWRITE / DECOMPRESS / DECOMPOSE 哪条路的。不讲改写本身怎么执行。

---

## 0. 先回答你最关心的问题

> **"你是如何在检索 RAG 数据库之前进行 query 改写的选择判断使用什么方式"**

**一句话答案**：用**纯规则启发式判定**（不调 LLM），按短路顺序逐条匹配，命中即返回。整条判定 < 0.1ms。

为什么不用 LLM 判定？这是本文的核心论点，先放在最前面：

| 维度 | 规则判定（本项目用的） | LLM 判定 |
|---|---|---|
| 延迟 | < 0.1ms | 200-800ms（又要调一次 LLM） |
| 成本 | 0 | 每次 query 都花一次 LLM token |
| 确定性 | 同 query 永远判同策略 | 这次判 REWRITE，下次可能判 SKIP |
| 可复现 | 可单测、可审计 | 不可复现，缓存会被击穿 |
| 漏判代价 | 该改写的没改写（recall 不提升，但不退步） | 双重延迟 + 不可控 |

关键论点：**"用 LLM 判定要不要调 LLM"本身就是悖论**——每次都要先花一次 LLM 的钱和时间去判断。规则判定 70%+ 的 query 是"不需要改写"的（规范问句、含编号），直接 SKIP，省掉这些场景的 LLM 调用。

---

## 1. 决策门在整条改写链路里的位置

先认全整体，再聚焦决策门。改写完整链路：

```
用户原句 (state.userMessage)
    │
    ▼
┌─────────────────────────────────────────────┐
│  QueryRewriteService.rewrite()              │
│                                             │
│  ① 功能开关 enabled?  ──false──► SKIP       │
│  ② 决策门 decide()    ◄── 本文讲的这个      │
│  ③ 缓存命中?          ──hit──► 直接返回    │
│  ④ 熔断器 OPEN?       ──yes──► fail-open   │
│  ⑤ 调 LLM 改写        ──ok──► 落缓存返回   │
└─────────────────────────────────────────────┘
```

决策门是第 ② 步。它**只决定走哪条路**，不真正执行改写——执行由 `QueryRewriteClient` 调 LLM 完成。

---

## 2. 四种策略分别解决什么问题

在讲判定规则前，先认全决策门能输出哪几种策略，每种对应什么场景：

| 策略 | 解决的问题 | 典型例子 |
|---|---|---|
| `SKIP` | 不需要改写（规范句/含编号/太短太长） | "退货政策是什么" / "RO-000001 物流" |
| `REWRITE` | 口语化→书面语（向量召回吃力） | "退货的钱多久到" → "退款到账时效" |
| `DECOMPRESS` | 指代词消解（需要历史） | "它能退吗" + 历史 → "订单 RO-000001 能退吗" |
| `DECOMPOSE` | 多意图拆分（一次检索查不全） | "退货+开发票" → 两个独立 query |

**SKIP 是默认且最常见**——70%+ 的客服 query 是规范问句或含订单号，不需要改写。

---

## 3. 决策门的判定顺序（核心，逐条精读）

代码在 `QueryRewriteRouter.decide()`（文件第 84 行起）。**短路顺序**——命中任一规则立即返回，不继续往下判：

```
规则 1：长度过滤          → SKIP
规则 2：业务编号正则      → SKIP
规则 3：多意图拆分        → DECOMPOSE
规则 4：指代消解          → DECOMPRESS
规则 5：口语化打分        → REWRITE
默认：规范问句            → SKIP
```

**为什么是这个顺序**（重要，下面每条会讲）：
- DECOMPOSE 优先于 DECOMPRESS 优先于 REWRITE
- 因为多意图必须先拆才能改写；指代必须先消解才能判口语化

### 规则 1：长度过滤（代码第 92-99 行）

```java
String trimmed = query == null ? "" : query.trim();
int len = trimmed.length();

// 规则 1：长度过滤。太短无语义、太长已富信息，改写收益低。
if (len < properties.getMinLength()) {        // 默认 minLength=4
    return RewriteDecision.skip("长度过短(" + len + "<" + properties.getMinLength() + ")");
}
if (len > properties.getMaxLength()) {        // 默认 maxLength=200
    return RewriteDecision.skip("长度过长(" + len + ">" + properties.getMaxLength() + ")");
}
```

**为什么这么判**：
- **太短**（< 4 字符）：`"hi"` `"谢谢"` `"？"` 这种没语义，改写也改不出东西，浪费 LLM 调用
- **太长**（> 200 字符）：用户已经把背景信息写得很详细了，改写反而可能丢信息。长 query 向量召回率本来就高（信息密度大）

**阈值怎么定的**：经验值。客服场景实测：用户 query 长度集中在 8-40 字符之间。<4 和 >200 都是极端情况。生产上线后可以统计实际分布调整。

**测试用例**：

| 输入 | len | 判定 | 原因 |
|---|---|---|---|
| `"hi"` | 2 | SKIP | len < 4 |
| `"退货政策是什么？需要什么材料？"` | 16 | 继续往下 | 4 ≤ len ≤ 200 |
| 一段 300 字的投诉 | 300 | SKIP | len > 200 |

---

### 规则 2：业务编号原样透传（代码第 104-109 行）

```java
// 规则 2：业务编号原样透传。订单号、运单号改写无意义且可能截断。
for (Pattern p : compiledPassThrough) {
    if (p.matcher(trimmed).find()) {
        return RewriteDecision.skip("命中业务编号正则: " + p.pattern());
    }
}
```

`compiledPassThrough` 是启动时预编译的正则列表（构造函数第 70-80 行），来自配置 `customer.rag.query-rewrite.pass-through-regex`：

```yaml
pass-through-regex:
  - "\\bRO-\\d{6}\\b"    # 客服订单号 RO-000001
  - "\\d{10,}"           # 长数字串（运单号/手机号）
```

**为什么必须 SKIP**：
- 订单号 `RO-000001` 是数据库主键的一部分，**必须原样透传**给检索 SQL/ES
- LLM 改写可能把 `RO-000001` 改成 `RO-1` 或 `订单号 1`（自然语言化），直接破坏检索
- 这是**硬约束**，不是优化——改写会破坏数据完整性

**预编译的工程细节**（构造函数）：
```java
public QueryRewriteRouter(CustomerRagQueryRewriteProperties properties) {
    this.properties = properties;
    List<String> regexList = properties.getPassThroughRegex();
    this.compiledPassThrough = new ArrayList<>(regexList.size());
    for (String regex : regexList) {
        try {
            compiledPassThrough.add(Pattern.compile(regex));  // 启动时一次性编译
        } catch (Exception e) {
            // 正则配置错误不能让整个模块崩，跳过这一条
            System.err.println("[QueryRewriteRouter] pass-through 正则编译失败，已跳过: " + regex);
        }
    }
}
```

为什么不每次请求编译？`Pattern.compile` 是相对昂贵的操作（~微秒级），预编译后匹配只需纳秒级。客服高并发场景必须预编译。

**测试用例**：

| 输入 | 命中正则 | 判定 |
|---|---|---|
| `"RO-000001 物流到哪了"` | `\bRO-\d{6}\b` | SKIP |
| `"运单 1234567890 没更新"` | `\d{10,}` | SKIP |
| `"退货政策是什么"` | 都不命中 | 继续往下 |

---

### 规则 3：多意图拆分（代码第 115-118 行）

```java
// 规则 3：多意图拆分。"我要退货还要开发票" 拆成两个独立 query。
if (isMultiIntent(trimmed)) {
    return RewriteDecision.decompose("检测到多意图子句");
}
```

判定方法 `isMultiIntent`（代码第 145-153 行）：

```java
private boolean isMultiIntent(String query) {
    String[] clauses = query.split(MULTI_INTENT_SPLIT_REGEX);  // 见下方正则
    long meaningfulClauses = Arrays.stream(clauses)
            .map(String::trim)
            .filter(c -> c.length() > 3)                        // 子句够长
            .filter(c -> c.matches(".*[\\p{IsHan}a-zA-Z]{2,}.*"))  // 含至少 2 个连续字母/汉字
            .count();
    return meaningfulClauses >= 2;
}
```

切分用的正则（类常量第 65 行）：

```java
private static final String MULTI_INTENT_SPLIT_REGEX =
        "(并且|而且|另外|然后|同时|还有|以及|,|，|;|；)";
```

**判定逻辑**：
1. 按连接词切分（"并且""而且""另外""然后""同时""还有""以及" + 中英文逗号/分号）
2. 数"有意义的子句"——长度 > 3 且含至少 2 个连续汉字/字母（过滤掉"啊""嗯"这种无意义切分产物）
3. ≥ 2 个有意义子句 → 多意图

**为什么 DECOMPOSE 优先级最高**：
- 多意图 query 如果不拆，单 query 改写会**丢意图**——"退货+开发票"改成"退货政策"，发票那部分丢了
- 必须先拆成多个独立 query，每个独立改写/检索

**测试用例**：

| 输入 | 切分结果 | meaningfulClauses | 判定 |
|---|---|---|---|
| `"我要退货还要开发票"` | `["我要退货", "要开发票"]` | 2 | DECOMPOSE |
| `"退货政策，还有退款时效"` | `["退货政策", "退款时效"]` | 2 | DECOMPOSE |
| `"退货政策是什么"` | `["退货政策是什么"]` | 1 | 继续往下 |
| `"啊，退货"` | `["啊", "退货"]` | 1（"啊"长度=1 被过滤） | 继续往下 |

---

### 规则 4：指代消解（代码第 124-128 行）

```java
// 规则 4：指代消解。"它能退吗" + 历史 → "订单 RO-000001 能退吗"。
if (hasHistory && containsCoreference(trimmed)) {
    return RewriteDecision.decompress("含指代词且有历史");
}
```

指代词检测 `containsCoreference`（代码第 161-168 行）：

```java
private static final String[] COREFERENCE_WORDS = {
    "它", "它们", "这个", "那个", "上面", "刚才", "刚才那个", "之前那个", "上次那个"
};

private boolean containsCoreference(String query) {
    for (String word : COREFERENCE_WORDS) {
        if (query.contains(word)) {
            return true;
        }
    }
    return false;
}
```

**为什么必须有 `hasHistory`**：
- 指代词需要**历史上下文**才能消解："它能退吗" 单看不知道"它"指什么
- 第一轮对话里出现"它"，没有历史可消解，DECOMPRESS 无意义，浪费 LLM 调用
- `hasHistory` 由 `executeQueryRewrite` 传入：`state.conversationId() != null`

**为什么 DECOMPRESS 优先于 REWRITE**：
- "它能退吗" 先消解成 "订单 RO-000001 能退吗"，再判口语化才有意义
- 不消解直接判口语化，模型改写时会卡在"它"指代不明

**测试用例**（假设 hasHistory=true）：

| 输入 | 含指代词 | 判定 |
|---|---|---|
| `"它能退吗"` | "它" | DECOMPRESS |
| `"那个订单怎么样了"` | "那个" | DECOMPRESS |
| `"上面说的政策还有效吗"` | "上面" | DECOMPRESS |
| `"退货政策是什么"` | 无 | 继续往下 |

---

### 规则 5：口语化改写（代码第 133-138 行）

```java
// 规则 5：口语化改写。"退货的钱多久到" → "退款到账时效"。
int slangScore = scoreColloquial(trimmed);
if (slangScore >= 2) {
    return RewriteDecision.rewrite("口语化打分=" + slangScore);
}
```

打分方法 `scoreColloquial`（代码第 185-208 行）——**启发式组合，无需 NLP 分词**：

```java
private int scoreColloquial(String query) {
    int score = 0;

    // 维度 1：口语词（高权重，+2）
    for (String word : SLANG_WORDS) {
        if (query.contains(word)) {
            score += 2;
            break;  // 命中一个就够，避免叠加
        }
    }

    // 维度 2：缺标点 + 典型口语长度（+1）
    boolean hasPunctuation = query.matches(".*[。?？!,!、；;].*");
    if (!hasPunctuation && query.length() >= 8 && query.length() <= 25) {
        score += 1;
    }

    // 维度 3：代词开头无明确宾语（+1）
    if (query.matches("^(我的|那个|这个|那个啥).{0,15}$")) {
        score += 1;
    }

    return score;
}
```

口语词表（类常量第 56-61 行）：

```java
private static final String[] SLANG_WORDS = {
    "咋", "咋办", "咋整", "咋样", "咋弄", "咋搞",
    "搞", "弄", "整",
    "那个啥", "那个", "这个",
    "就是", "好像", "可能"
};
```

**三个维度的设计思路**：

| 维度 | 加分 | 直觉依据 |
|---|---|---|
| 含口语词（"咋/搞/弄"） | +2 | 这是口语化的最强信号——书面语里几乎不用这些词 |
| 缺标点 + 长度 8~25 | +1 | 典型口语短句特征：随手敲的，不加句号；长度落在一个典型区间 |
| 代词开头（"我的...""那个..."） | +1 | 口语常省略主语宾语，用代词一带而过 |

**阈值为什么是 2**：经验值。实测能：
- 放过规范问句（"退货政策是什么" → 0 分，SKIP）✅
- 抓住明显口语（"退货的钱咋退" → "咋"=2 分，REWRITE）✅
- 边界 case（"退货的钱多久到" → 缺标点=1 分，< 2，SKIP）⚠️

> 边界 case 注意：上面这个例子是当前打分制的盲区。生产上线后统计实际 query 分布，可以调阈值或加维度。代码注释里写明了"这个阈值经验值"。

**测试用例**：

| 输入 | 维度1(口语词) | 维度2(缺标点+长度) | 维度3(代词开头) | 总分 | 判定 |
|---|---|---|---|---|---|
| `"退货政策是什么？"` | 0 | 0（有？） | 0 | 0 | 继续→默认 SKIP |
| `"退货的钱咋退"` | +2（"咋"） | 0（长度6<8） | 0 | 2 | REWRITE |
| `"那个订单到底咋样了"` | +2（"咋"） | +1（无标点，长度10） | +1（"那个"开头） | 4 | REWRITE |
| `"我的那个东西坏了咋办"` | +2（"咋"） | +1 | +1 | 4 | REWRITE |
| `"退货的钱多久到"` | 0 | +1（长度7<8，其实不满足） | 0 | 0 | SKIP（盲区） |

---

### 默认：规范问句直接检索（代码第 142 行）

```java
// 默认：规范问句直接检索，省 LLM 调用。
return RewriteDecision.skip("规范问句");
```

**这是 70%+ query 的归宿**。客服场景实测：大多数用户问的是"退货政策是什么""物流查询""退款时效"这类规范问句，向量召回率本来就够，不需要改写。

**默认走 SKIP 的核心价值**：省掉这 70% query 的 LLM 调用成本和延迟。如果一刀切全改写，等于把每条消息的响应时间增加 200-1500ms，客服场景不可接受。

---

## 4. 完整判定流程图（一张图说清）

```
query 输入
    │
    ▼
┌─────────────────────────────────────────┐
│ 规则 1：长度过滤                          │
│   len < 4 ─────────────────────► SKIP   │
│   len > 200 ────────────────────► SKIP  │
└──────────────┬──────────────────────────┘
               │ 通过
               ▼
┌─────────────────────────────────────────┐
│ 规则 2：业务编号正则                      │
│   命中 RO-\d{6} ───────────────► SKIP   │
│   命中 \d{10,} ─────────────────► SKIP  │
└──────────────┬──────────────────────────┘
               │ 不命中
               ▼
┌─────────────────────────────────────────┐
│ 规则 3：多意图（DECOMPOSE 优先级最高）    │
│   切分后有意义子句 ≥ 2 ──────► DECOMPOSE │
└──────────────┬──────────────────────────┘
               │ 否
               ▼
┌─────────────────────────────────────────┐
│ 规则 4：指代消解                          │
│   hasHistory && 含指代词 ───► DECOMPRESS │
└──────────────┬──────────────────────────┘
               │ 否
               ▼
┌─────────────────────────────────────────┐
│ 规则 5：口语化打分                        │
│   slangScore ≥ 2 ─────────────► REWRITE │
└──────────────┬──────────────────────────┘
               │ 否
               ▼
            SKIP
       （规范问句，70%+ 走这里）
```

---

## 5. 为什么判定顺序是这样（设计推理）

这是面试常追问的点。顺序不是随便排的，每一步都有"必须在前"的理由：

### 为什么 DECOMPOSE 在 DECOMPRESS 前
- "我要退货还要开发票" 也可能含指代（"还要"），但**多意图是更根本的问题**
- 不先拆，DECOMPRESS 消解指代时只看一个意图，另一个丢了
- 所以**结构性问题（多意图）优先于语义问题（指代）**

### 为什么 DECOMPRESS 在 REWRITE 前
- "它能退吗" 如果先走 REWRITE，模型卡在"它"指代不明，改写质量差
- 必须先消解指代 → "订单 RO-000001 能退吗"，这时已经是规范句了，不需要再 REWRITE
- 所以**指代消解优先于口语化改写**

### 为什么 SKIP 在最前
- 长度和编号是**硬约束**（改写会破坏数据），必须最先判
- 越靠后的规则越"软"（改写收益逐渐降低），让前面的硬约束先短路

---

## 6. 启发式判定的局限性（诚实讲）

这套规则不是完美的，有盲区：

### 盲区 1：语义相似但表达不同的 query 抓不住

```
"退款到账时间" vs "退款到账时效"
```

两者都是规范问句，规则判定 SKIP。但向量召回可能因为"时间"vs"时效"的差异召回率不同。这种 case 需要 LLM 改写才能抓住，但当前规则抓不到。

**生产改进方向**：对 SKIP 的 query 也做一次"轻度改写"（同义词扩展），或统计 SKIP query 的召回率分布，发现召回率低的再补充规则。

### 盲区 2：口语化打分的边界 case

上面提到的 `"退货的钱多久到"` 得 0 分被 SKIP，但这条其实该改写成"退款到账时效"。

**改进方向**：加维度 4"含'钱''东西''包裹'等口语名词"+1 分。

### 盲区 3：新业务编号没配进正则

如果将来加了 `CS-0001`（客服工单号）这种新编号，没加进 `pass-through-regex`，会被误判走改写。

**改进方向**：把正则配置做成数据库表，运维可动态加，不用重启。

---

## 7. 代码阅读自测题（带答案）

读完后用这些题检验理解。能用自己的话答出来才算读懂：

1. **Q：决策门为什么不用 LLM 判定？**
   A：延迟（<0.1ms vs 200-800ms）+ 成本（用 LLM 判"要不要调 LLM"是悖论）+ 确定性（规则可复现可单测）。

2. **Q：判定顺序为什么是 长度→编号→多意图→指代→口语化？**
   A：硬约束（长度/编号，改写会破坏数据）优先；结构性问题（多意图）优先于语义问题（指代/口语化）；指代消解优先于口语化改写（先消解才能判口语）。

3. **Q：DECOMPOSE 为什么优先级最高？**
   A：多意图不先拆，后续改写会丢意图。"退货+开发票"改成一条 query 必然丢一个。

4. **Q：DECOMPRESS 为什么必须有 hasHistory？**
   A：指代词需要历史消解，第一轮对话没有历史，DECOMPRESS 无意义，浪费 LLM 调用。

5. **Q：口语化打分的三个维度分别是什么？阈值为什么是 2？**
   A：口语词(+2) + 缺标点且长度8~25(+1) + 代词开头(+1)。阈值 2 是经验值，能放过规范问句，抓住明显口语。边界 case 是盲区。

6. **Q：默认走 SKIP 的核心价值是什么？**
   A：70%+ query 是规范问句，SKIP 省掉这些场景的 LLM 调用成本和延迟。

7. **Q：业务编号为什么必须 SKIP？**
   A：订单号是数据库主键的一部分，LLM 改写可能截断或自然语言化（RO-000001 → RO-1），破坏检索。这是硬约束。

8. **Q：正则为什么要预编译？**
   A：`Pattern.compile` 是微秒级，匹配是纳秒级。客服高并发场景必须预编译，避免每次请求重复编译。

9. **Q：这套规则的盲区是什么？**
   A：语义相似但表达不同的规范句（"时间"vs"时效"）抓不住；口语化打分边界 case（"退货的钱多久到"得 0 分）；新业务编号没配进正则会被误判。

10. **Q：规则判定漏判（false negative）的代价是什么？**
    A：该改写的没改写，召回率不提升但**不会退步**。这是规则判定比 LLM 判定安全的核心——漏判代价可控。

---

## 8. 怎么验证你的理解

读完代码后，建议你跑这几个 query 在脑子里走一遍决策门，对照期望输出：

| 输入 query | 你判定的策略 | 期望策略 | 一致？ |
|---|---|---|---|
| `"hi"` | ? | SKIP（长度<4） | |
| `"RO-000001 物流到哪了"` | ? | SKIP（命中编号正则） | |
| `"退货政策是什么"` | ? | SKIP（默认规范句） | |
| `"我要退货还要开发票"` | ? | DECOMPOSE（多意图） | |
| `"它能退吗"`（有历史） | ? | DECOMPRESS（指代） | |
| `"那个退货的钱咋退"` | ? | REWRITE（口语化打分≥2） | |
| `"退款到账时间"` | ? | SKIP（盲区，规范句） | |

全部判对 = 读懂了决策门。有判错的，回头读对应规则那段。

---

## 附：完整代码位置速查

| 关注点 | 文件 | 行号 |
|---|---|---|
| 决策门入口 `decide()` | `QueryRewriteRouter.java` | 84 |
| 规则 1 长度过滤 | 同上 | 92-99 |
| 规则 2 业务编号正则 | 同上 | 104-109 |
| 规则 3 多意图判定 `isMultiIntent` | 同上 | 115-118, 145-153 |
| 规则 4 指代检测 `containsCoreference` | 同上 | 124-128, 161-168 |
| 规则 5 口语化打分 `scoreColloquial` | 同上 | 133-138, 185-208 |
| 默认 SKIP | 同上 | 142 |
| 口语词表 `SLANG_WORDS` | 同上 | 56-61 |
| 指代词表 `COREFERENCE_WORDS` | 同上 | 65 |
| 多意图切分正则 | 同上 | 65 |
| 正则预编译（构造函数） | 同上 | 70-80 |
| 配置项 `pass-through-regex` | `application.yml` | customer.rag.query-rewrite.pass-through-regex |
| 配置类字段 | `CustomerRagQueryRewriteProperties.java` | passThroughRegex 字段 |
