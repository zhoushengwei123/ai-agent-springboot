# Java 中高级面试题库(5 年经验 + AI Agent 方向)

> 适用人群:5 年 Java 开发经验,主攻 AI Agent / Spring AI 方向。
> 每题结构:核心答案 → 原理深挖 → 实战/项目体现。
>
> 共 15 题,分 5 轮:Java 基础 & JVM、并发、Spring & Spring Boot、数据库 & 中间件、AI Agent 项目实战。

---

## 目录

- [第一轮:Java 基础 & JVM](#第一轮java-基础--jvm)
  - [Q1. HashMap 底层结构、红黑树、扩容、负载因子](#q1-hashmap-底层结构红黑树扩容负载因子)
  - [Q2. 对象从创建到回收 + GC Roots](#q2-对象从创建到回收--gc-roots)
  - [Q3. G1 vs CMS、生产选型](#q3-g1-vs-cms生产选型)
- [第二轮:并发](#第二轮并发)
  - [Q4. synchronized vs ReentrantLock + 锁升级](#q4-synchronized-vs-reentrantlock--锁升级)
  - [Q5. ThreadPoolExecutor 七参数 + 调优 + 为什么禁用 Executors](#q5-threadpoolexecutor-七参数--调优--为什么禁用-executors)
  - [Q6. ThreadLocal 原理 + 内存泄漏 + InheritableThreadLocal](#q6-threadlocal-原理--内存泄漏--inheritablethreadlocal)
- [第三轮:Spring & Spring Boot](#第三轮spring--spring-boot)
  - [Q7. Bean 生命周期 + 循环依赖 + 三级缓存](#q7-bean-生命周期--循环依赖--三级缓存)
  - [Q8. @Transactional 失效场景](#q8-transactional-失效场景)
  - [Q9. Spring Boot 自动装配原理](#q9-spring-boot-自动装配原理)
- [第四轮:数据库 & 中间件](#第四轮数据库--中间件)
  - [Q10. InnoDB 索引:B+ 树、聚簇索引、回表、覆盖索引](#q10-innodb-索引b-树聚簇索引回表覆盖索引)
  - [Q11. 慢 SQL 排查 + explain](#q11-慢-sql-排查--explain)
  - [Q12. 缓存穿透/击穿/雪崩](#q12-缓存穿透击穿雪崩)
- [第五轮:AI Agent 项目实战](#第五轮ai-agent-项目实战)
  - [Q13. AI Agent 调用大模型:超时、重试、流式](#q13-ai-agent-调用大模型超时重试流式)
  - [Q14. 多轮对话上下文存储 + 长记忆设计](#q14-多轮对话上下文存储--长记忆设计)
  - [Q15. Spring AI 2.0 ToolCallingAdvisor 的 breaking change](#q15-spring-ai-20-toolcallingadvisor-的-breaking-change)

---

# 第一轮:Java 基础 & JVM

## Q1. HashMap 底层结构、红黑树、扩容、负载因子

**核心答案:**
- JDK 1.8:`数组 + 链表 + 红黑树`。
- put 时:先对 key 求 hash(`(h = key.hashCode()) ^ (h >>> 16)` 扰动,让高位也参与运算减少碰撞),定位桶位 `(n-1) & hash`,桶空直接放;有值则比较 key,相同覆盖,不同尾插链表。
- 链表长度 **> 8 且数组容量 ≥ 64** 时转红黑树;红黑树节点 **≤ 6** 时退化为链表。
- 扩容:当 `size > capacity * 0.75(负载因子)` 时扩容,容量翻倍(2 的幂),元素重新定位(原位置 或 原位置 + 旧容量)。

**原理深挖(必答的"为什么"):**
1. **为什么引入红黑树**:hash 碰撞严重时链表查找退化为 O(n),恶意构造 hash 可引发 DoS(早期 Tomcat 等被攻击过)。红黑树把最坏查找降到 O(log n)。
2. **为什么阈值是 8**:源码注释里 Java 大神算过,hash 碰撞频率服从泊松分布,在负载因子 0.75 下,一个桶里 8 个节点的概率约 `0.00000006`,几乎不会发生。所以正常情况下还是链表,树化是兜底防御。退化阈值 6 而不是 8 是为了避免 7、8 之间频繁来回转换(抖动)。
3. **为什么负载因子 0.75**:时间和空间的折中。太大(如 1)空间省但碰撞多查找慢;太小(如 0.5)碰撞少但频繁扩容浪费空间。0.75 是数学上让"桶满概率"和"查询效率"达到平衡的经验值,且 `capacity * 0.75` 在 capacity 为 2 的幂时是整数,运算高效。
4. **为什么容量是 2 的幂**:这样 `(n-1) & hash` 等价于 `hash % n` 但位运算更快;扩容时只需看 hash 的新增高位 bit 是 0 还是 1 就能决定新位置(原位 or 原位+旧容量),无需重算 hash。
5. **为什么 1.8 改成尾插**:1.7 头插在多线程扩容时会形成环形链表导致死循环(CPU 100%),尾插虽然仍非线程安全,但避免了死循环。

**追问点:** `HashMap` 线程安全怎么办?→ `ConcurrentHashMap`(1.8 用 CAS + synchronized 锁桶头节点,锁粒度细)。

---

## Q2. 对象从创建到回收 + GC Roots

**核心答案:**

对象生命周期:
1. **创建**:类加载检查 → 分配内存(指针碰撞 / 空闲列表,取决于堆是否规整)→ 内存空间初始化零值 → 设置对象头(Class 元信息、hash、GC 分代年龄)→ `<init>` 执行。
2. **存活**:在堆中被引用。
3. **回收**:经过可达性分析判定为不可达 → 若重写了 `finalize()` 且未被调用过,放入 F-Queue 由 Finalizer 线程执行 → 真正回收。

**可达性分析 & GC Roots:**
从 GC Roots 开始向下搜索,搜索路径叫引用链。不在引用链上的对象可回收。**GC Roots 包括:**
1. 虚拟机栈中局部变量表里引用的对象(方法内 new 的对象)。
2. 方法区中类静态属性引用的对象。
3. 方法区中常量引用的对象。
4. 本地方法栈(JNI)引用的对象。
5. Java 虚拟机内部的引用(如基本类型对应的 Class 对象、常驻异常对象)。
6. 被 synchronized 持有的对象。
7. 反映 JVM 内部情况的 JMXBean、JVMTI 等(视 GC 实现而定)。

**原理深挖:**
- 为什么要可达性分析而不是引用计数?→ 引用计数无法解决循环引用(A 引用 B,B 引用 A,谁都不为 0)。
- 三种引用:`StrongReference`(普通)、`SoftReference`(内存不足才回收,适合缓存)、`WeakReference`(下次 GC 必回收,如 `ThreadLocal` 的 map)、`PhantomReference`(对象回收时收到通知,最弱)。

---

## Q3. G1 vs CMS、生产选型

**核心答案:**

| 维度 | CMS(1.4 推出,1.9 废弃) | G1(1.9 默认,长期主流) |
|---|---|---|
| 算法 | 标记-清除(老年代,有碎片) | 标记-复制 + 整理(Region 级别) |
| 内存划分 | 物理分代(连续) | 逻辑分代,堆切成 2048 个 Region(每个 1~32MB) |
| 停顿 | 初始标记/重新标记有 STW,并发标记/清除阶段并发 | 可设置 `-XX:MaxGCPauseMillis` 目标停顿 |
| 碎片 | 有,碎片多了 Full GC(Final Marking + Serial Old 单线程,慢) | 无,Region 复制天然整理 |
| 适合堆 | 小堆(< 6G) | 大堆(6G 以上甚至几十 G) |

**选型:**
- 堆大、对延迟敏感 → G1(几乎现代生产标配)。
- JDK 9+ 已经默认 G1,JDK 14 移除了 CMS。
- 超低延迟(几 ms)场景考虑 ZGC(JDK 11 引入,JDK 15 生产可用,着色指针 + 读屏障,STW < 10ms)或 Shenandoah。

**实战追问:** G1 的 `MaxGCPauseMillis` 不是越小越好。设太小会让 G1 缩小回收集合(只回收少量垃圾多的 Region),导致老年代涨快,最终 Full GC。一般 200ms 合理,别低于 100ms。

---

# 第二轮:并发

## Q4. synchronized vs ReentrantLock + 锁升级

**核心答案:**

| 维度 | synchronized | ReentrantLock |
|---|---|---|
| 性质 | JVM 关键字,基于 Monitor(对象头) | JDK 类,基于 AQS |
| 释放 | 自动(出代码块) | 手动 `unlock()`,必须放 finally |
| 公平性 | 非公平 | 可公平可非公平 |
| 可中断 | 不可 | `lockInterruptibly()` 可 |
| 尝试获取 | 不可 | `tryLock(timeout)` 可 |
| 多条件 | 一个 wait/notify 队列 | 多 `Condition` |

**synchronized 锁升级(JDK 1.6 后,对象头 Mark Word 记录锁状态):**
1. **无锁**:刚创建。
2. **偏向锁**:第一个线程来,把 Mark Word 里的线程 ID 设成自己。下次同一线程进来直接对比 ID,无 CAS。**适合单线程反复进出同一锁**。
3. **轻量级锁**:出现第二个线程竞争,撤销偏向,CAS 把 Mark Word 指向线程栈帧里的锁记录。失败则**自旋**(不挂起,空转等一会)。
4. **重量级锁**:自旋超过阈值(自适应自旋)还没拿到,升级为重量级锁,Mark Word 指向 Monitor 对象(c++ ObjectMonitor),未抢到的线程进入等待队列,挂起(`park`),由 OS 调度,开销大。

**原理深挖:**
- 升级是单向的(不能降级,但批量回退偏向有特殊场景)。
- JDK 15 默认禁用了偏向锁(争议大,维护成本高),所以新项目可弱化这块。
- 自旋锁在锁占用时间短时省了线程切换开销,但占用时间长会浪费 CPU——所以锁竞争激烈、持锁久时直接上 `ReentrantLock` 或重构。

---

## Q5. ThreadPoolExecutor 七参数 + 调优 + 为什么禁用 Executors

**核心答案(7 参数):**

```java
public ThreadPoolExecutor(
    int corePoolSize,           // 1. 核心线程数(即使空闲也保留)
    int maximumPoolSize,        // 2. 最大线程数
    long keepAliveTime,         // 3. 非核心线程空闲存活时间
    TimeUnit unit,              // 4. 时间单位
    BlockingQueue<Runnable> workQueue,  // 5. 任务队列
    ThreadFactory threadFactory,        // 6. 线程工厂(起名、daemon)
    RejectedExecutionHandler handler    // 7. 拒绝策略
)
```

**执行流程(必背):**
1. 线程数 < corePoolSize → 新建核心线程执行。
2. 否则 → 入 workQueue。
3. 队列满 → 线程数 < maximumPoolSize → 新建非核心线程。
4. 队列满 + 线程到 max → 触发拒绝策略。

**4 种拒绝策略:**
- `AbortPolicy`(默认):抛 `RejectedExecutionException`。
- `CallerRunsPolicy`:谁提交谁执行(回退到调用线程,有反压效果,**生产常用**)。
- `DiscardPolicy`:默默丢弃。
- `DiscardOldestPolicy`:丢队列里最老的任务,再 submit 当前。

**为什么禁用 `Executors.newFixedThreadPool` / `newCachedThreadPool`:**
- `newFixedThreadPool`:队列是 `LinkedBlockingQueue`(无界,默认 `Integer.MAX_VALUE`)→ 任务堆积 OOM。
- `newCachedThreadPool`:maxPoolSize 是 `Integer.MAX_VALUE` → 无限创建线程 OOM。
- 阿里规距明确要求用 `ThreadPoolExecutor` 手动构造,**可控队列长度和最大线程**。

**调优经验:**
- CPU 密集型:`core ≈ N+1`(N 是 CPU 核数,+1 是因为偶发的页缺失等停顿需要切换)。
- IO 密集型:`core ≈ 2N`(线程大部分时间在等 IO,可以多放)。
- 实战更精确:`N * (1 + 等待时间/计算时间)`。
- 配合监控(美团动态参数中心)实时调整,而不是拍脑袋。

---

## Q6. ThreadLocal 原理 + 内存泄漏 + InheritableThreadLocal

**核心答案:**
- 每个 `Thread` 对象里有一个字段 `ThreadLocalMap threadLocals`。
- `ThreadLocalMap` 是 `ThreadLocal` 内部类,key 是 **ThreadLocal 对象的弱引用**,value 是我们存的值(**强引用**)。
- `threadLocal.set(value)` 实际是 `当前线程.threadLocals.put(this, value)`。

**内存泄漏链(必答):**

```
Thread (强) → ThreadLocalMap → Entry
                                ├─ key: 弱引用 ThreadLocal  ← gc 后变 null
                                └─ value: 强引用 Object      ← 泄漏!
```

`ThreadLocal` 外部无强引用被 GC,key 变 null,但 value 还被 Entry 强引用着,且 Entry 又被 Thread(长生命周期,如线程池)持有 → value 永远回收不了。

**怎么避免:**
1. **用完必 `remove()`**,尤其在线程池场景(线程复用,Thread 对象常驻)。
2. ThreadLocal 设计成弱引用 key 就是为了缓解,但不能根治,所以 remove 是唯一正解。

**InheritableThreadLocal:**
- 父线程创建子线程时,会把父线程的 InheritableThreadLocal 值拷贝给子线程。
- **局限**:只在 `new Thread()` 创建子线程那一刻拷贝一次,**线程池场景失效**(线程池线程早就建好了,任务执行时已经无法继承父任务的上下文)。
- 解决方案:`TransmittableThreadLocal`(阿里开源 TTL),通过装饰 Runnable/线程池,在 submit 时把主线程上下文捕获,run 时塞进工作线程,run 完清理。**这是全链路追踪/日志 traceId 传递的核心**。

**项目体现:** AI Agent 项目里,如果是 HTTP 请求触发的对话,RequestContext、用户 ID、会话 ID 这类上下文,在线程池异步调用大模型时就得用 TTL,否则 traceId 会丢。

---

# 第三轮:Spring & Spring Boot

## Q7. Bean 生命周期 + 循环依赖 + 三级缓存

**Bean 生命周期(简化版):**
1. **实例化**(调构造方法,`createBeanInstance`)。
2. **属性填充**(`populateBean`,注入依赖、`@Autowired`)。
3. **初始化**:
   - `Aware` 接口回调(`BeanNameAware`、`ApplicationContextAware` 等)。
   - `BeanPostProcessor.postProcessBeforeInitialization`(如 `@PostConstruct`)。
   - `InitializingBean.afterPropertiesSet` / 自定义 `init-method`。
   - `BeanPostProcessor.postProcessAfterInitialization`(**AOP 代理就在这一步生成**)。
4. **使用**。
5. **销毁**:`DisposableBean.destroy` / `destroy-method`。

**循环依赖(典型:A 依赖 B,B 依赖 A):**

三级缓存(都在 `DefaultListableBeanFactory`):

| 缓存 | 名字 | 放什么 |
|---|---|---|
| 一级 | `singletonObjects` | **完整**的成品单例(初始化好的) |
| 二级 | `earlySingletonObjects` | **早期引用**(实例化但未初始化,可能是代理) |
| 三级 | `singletonFactories` | `ObjectFactory`(一个工厂,调它才产出早期引用) |

**流程(A 注入 B,B 注入 A):**
1. 创建 A,实例化后把 A 的 ObjectFactory 放入三级缓存。
2. A 填充属性 → 发现要 B → 去创建 B。
3. B 实例化 → 填充属性 → 发现要 A → 从三级缓存拿到 A 的 ObjectFactory,调用得到 A 的早期引用,**放入二级缓存,移除三级**。
4. B 完成初始化,放一级缓存。
5. A 拿到 B,继续完成初始化,放一级缓存。

**为什么三级而不是两级(必答深挖):**
- 如果 A 被 AOP 代理了,B 注入的应该是代理对象而不是原始 A。
- 三级缓存存的是 ObjectFactory,只有真正发生循环依赖时才调 `getObject()` 触发代理创建(懒生成),避免所有 Bean 一上来就被强制代理。
- **如果只用二级,代理对象只能提前无条件生成,违反了 Spring「代理应在初始化后生成」的设计**。

**局限:**
- 只能解决**单例 setter 注入**的循环依赖。
- **构造器注入**无法解决(实例化阶段就需要依赖,这时还没进缓存)。
- `@Async` 标注的 Bean 出现循环依赖也会报错(`AsyncAnnotationBeanPostProcessor` 在初始化后才增强,但循环依赖场景下会暴露早期对象)。

---

## Q8. @Transactional 失效场景

**核心答案(失效六大场景):**
1. **方法非 public**:Spring AOP 默认只对 public 方法生效(`AbstractFallbackTransactionAttributeSource` 里有判断)。
2. **自调用**:同一个类里 A 方法调 B 方法(`@Transactional` 在 B 上),`this.B()` 不走代理,事务失效。根因:**AOP 基于动态代理,自调用是目标对象本身调用,绕过了代理对象**。
3. **异常被 catch 吃掉**:`@Transactional` 默认通过检测方法是否抛异常来回滚,catch 了就不回滚。
4. **异常类型不对**:默认只回滚 `RuntimeException` 和 `Error`,checked 异常(如 `IOException`)不回滚。需 `@Transactional(rollbackFor = Exception.class)`。
5. **数据库引擎不支持事务**:如 MySQL MyISAM。
6. **Bean 没被 Spring 管理**(new 出来的对象),或 `@Transactional` 标在 `final`/`static` 方法上(无法被代理)。

**自调用根因 + 解决方案:**
- 根因:Spring AOP 是**运行时动态代理**(`CGLIB` 或 JDK Proxy),事务通知织入在代理对象上。`this.B()` 调用的是原始对象的方法,代理拦截不到。
- 解决:
  1. 把 B 方法拆到另一个类,通过注入调用。
  2. 注入自己:`@Autowired private XxxService self; self.B();`(注意:Spring 4.3+ 解决了自注入循环依赖)。
  3. `AopContext.currentProxy()` 拿到当前代理(需 `@EnableAspectJAutoProxy(exposeProxy = true)`)。

**实战追问:** `@Transactional` 加在 Controller 还是 Service?→ Service(业务边界)。传播行为(`REQUIRED` 默认、`REQUIRES_NEW` 独立事务、`NESTED` 保存点回滚)也是高频追问点。

---

## Q9. Spring Boot 自动装配原理

**核心答案:**
入口:`@SpringBootApplication` 上的 `@EnableAutoConfiguration`,这个注解通过 `@Import(AutoConfigurationImportSelector.class)` 引入选择器。

**流程:**
1. `AutoConfigurationImportSelector.selectImports()` 调 `getCandidateConfigurations()`。
2. `SpringFactoriesLoader.loadFactoryNames()` 读取所有 jar 包下 `META-INF/spring.factories` 文件(`spring-boot-2.7` 后改为 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`)。
3. 把 key 为 `EnableAutoConfiguration` 的所有配置类(几百个)返回。
4. 通过 `@Conditional` 系列注解过滤(满足条件才装配):
   - `@ConditionalOnClass`:类路径有某类才生效。
   - `@ConditionalOnMissingBean`:容器里没有某 Bean 才生效(用户自定义优先)。
   - `@ConditionalOnProperty`:配置里有某 key 才生效。

**为什么这么设计:** 实现「约定大于配置」——引入 starter 依赖即用,不需要写 XML,但保留了完全可覆盖的能力(用户自定义 Bean 优先级高于自动装配)。

**项目体现(必答):**
- 引入 `spring-ai-openai-spring-boot-starter`,本质就是它有 `META-INF/spring/...imports`,声明了 `OpenAiChatModelAutoConfiguration`,类路径有 `OpenAiApi` 类就自动装配一个 `OpenAiChatModel` Bean。
- `application.yml` 里写 `spring.ai.openai.api-key=xxx` 就是通过 `@ConfigurationProperties` 绑定到 `ChatModelProperties`。
- 这就是为什么 Spring AI「引入依赖 + 配 yml 就能用」。

---

# 第四轮:数据库 & 中间件

## Q10. InnoDB 索引:B+ 树、聚簇索引、回表、覆盖索引

**核心答案:**

**为什么用 B+ 树不用 B 树/红黑树:**
- B 树:非叶子节点也存数据 → 单节点能放的 key 少 → 树更高 → 磁盘 IO 更多。B+ 树只有叶子存数据,非叶子只放索引,**扇出更大**(一个 16KB 页能放上千个 key),3 层就能存千万级数据,IO 次数固定 = 树高。
- 红黑树:二叉,树高远高于 B+,IO 次数爆炸。
- B+ 树叶子节点之间**双向链表**,范围查询(`between`、`>`、`order by`)直接顺着链表走,O(1) 起步。

**聚簇索引 vs 非聚簇(二级)索引:**
- **聚簇索引**:叶子节点存**完整行数据**。InnoDB 的主键索引就是聚簇索引。一张表只有一个。如果没有主键,InnoDB 选第一个唯一非空索引,再没有就生成隐藏的 `row_id`。
- **二级索引(辅助索引)**:叶子节点只存索引列值 + 主键值。需要拿主键再去聚簇索引查完整行。

**回表:** 用二级索引查到主键 → 再去聚簇索引查完整行的过程,叫回表(多一次 IO)。

**覆盖索引:** 查询所需的列(包括 select、where、order by 涉及的)都在二级索引里,**不用回表**。explain 里 Extra 显示 `Using index` 就是覆盖索引。

**实战建索引经验:**
- 高频 where、order by、group by、join on 的列建索引。
- 联合索引遵循**最左前缀原则**,区分度高的列放前面。
- 索引列尽量别做函数运算(`where date(create_time)='2026-07-11'` 会让索引失效,应改 `create_time >= '2026-07-11 00:00:00' and < '2026-07-12'`)。

---

## Q11. 慢 SQL 排查 + explain

**排查路径:**
1. 开慢查询日志(`slow_query_log=ON`,`long_query_time=1`)。
2. 用 `pt-query-digest` 分析热点 SQL。
3. `explain` 看执行计划。

**explain 关键字段:**

| 字段 | 看什么 |
|---|---|
| `type` | 访问类型,从好到坏:`system > const > eq_ref > ref > range > index > ALL`。`ALL` 全表扫描必须优化。生产至少到 `range` 或 `ref`。 |
| `key` | 实际用的索引。NULL 表示没走索引。 |
| `rows` | 预估扫描行数,越小越好。 |
| `Extra` | `Using index`(覆盖索引,好)、`Using filesort`(额外排序,差)、`Using temporary`(用了临时表,差)、`Using where`(用了 where 过滤) |

**实战优化顺序:**
1. 先看有没有索引、有没有走索引(`type=ALL`、`key=NULL` 直接补索引)。
2. 看有没有 `Using filesort`/`Using temporary` → 优化 order by、group by 字段顺序。
3. 行数过大 → 检查 where 条件是否走了过滤索引、是否回表过多 → 建联合索引覆盖。
4. 仍慢 → 看 SQL 本身(避免 `select *`、避免大 IN、避免 join 太多表、分页深翻用游标 `where id > last_id limit n`)。

---

## Q12. 缓存穿透/击穿/雪崩

| 问题 | 含义 | 解决方案 |
|---|---|---|
| **穿透** | 查一个**根本不存在**的数据(恶意攻击),每次都打到 DB | 1. 缓存空值(null,设短过期)<br>2. **布隆过滤器**(前置过滤,不存在一定不存在)<br>3. 接口层参数校验 |
| **击穿** | 一个**热点 key 过期**瞬间,海量请求直接打 DB | 1. **互斥锁**(只放一个请求查 DB,其他等)<br>2. 热点 key 永不过期,后台异步刷新<br>3. 逻辑过期 |
| **雪崩** | **大量 key 同时过期** 或 Redis 挂了,DB 瞬间压力爆 | 1. 过期时间加随机数(`ttl + random`)<br>2. Redis 集群 + 哨兵/Cluster 高可用<br>3. 多级缓存(本地 Caffeine + Redis)<br>4. 服务降级、限流熔断 |

**深挖点:**
- 布隆过滤器原理:位数组 + 多个 hash,可能误判(说有,实际可能没有)但不会漏判(说没有,就一定没有)。`Guava BloomFilter` 或 `Redisson RBloomFilter`(分布式)。
- 互斥锁实现:`set key value NX PX timeout` 加锁,处理完释放。注意要校验锁的 value(用 UUID 防止别人误删自己的锁),释放用 Lua 脚本保证原子性。

---

# 第五轮:AI Agent 项目实战

## Q13. AI Agent 调用大模型:超时、重试、流式

**面试官视角的考点:** 是否把"调 LLM"当成普通的 RPC/HTTP 来做生产化设计。

**答案要点:**

**超时:**
- 必须分层设置:连接超时(`connectTimeout`,几秒)、读取超时(`readTimeout`,LLM 生成慢,设 30-60s)。
- Spring AI 用 `RestClient` / `WebClient`,通过 `RestClientConfigurer` 或 `ChatModelProperties` 配置。

**重试:**
- 区分**可重试异常**(网络抖动、429 限流、5xx 服务端错误)和**不可重试异常**(400 参数错、401 鉴权失败)。
- Spring AI 内置 `RetryTemplate`,支持指数退避(`ExponentialBackOffPolicy`)。
- 自定义重试建议:`Spring Retry`(`@Retryable` + `@Recover`),生产中重试 3 次、退避 1s/2s/4s。

**流式返回(SSE):**
- 大模型逐 token 输出,用 **Server-Sent Events**(SSE)推给前端。
- Spring AI 2.0:`chatModel.stream(prompt)` 返回 `Flux<ChatResponse>`(响应式)。
- Controller 层用 `SseEmitter` 或 `Flux<ChatResponse>` + `produces = MediaType.TEXT_EVENT_STREAM_VALUE`。
- 前端用 `EventSource` 监听。

**可靠性进阶:**
- **降级**:主模型挂了,降级到备用模型(主 OpenAI,备通义千问/智谱)。配合 `@Sentinel` 或 `Resilience4j` 熔断。
- **限流**:令牌桶限制单用户 QPS,防止成本失控。
- **异步**:耗时不阻塞 HTTP 线程,丢消息队列(Kafka/RocketMQ)异步处理,前端轮询或 WebSocket 取结果。
- **超长上下文**:超过 token 限制要分片、滑动窗口、摘要压缩。

---

## Q14. 多轮对话上下文存储 + 长记忆设计

**项目体现(必答):**

**存储方案分层:**
1. **短期会话内存**(上下文窗口):最近 N 轮的 user/assistant 消息,放 Redis(key 是 sessionId,有过期时间)或数据库。每轮请求带上,LLM 才有"记忆"。
2. **持久化会话**:MySQL 表 `conversation` + `conversation_message`,存完整对话历史,会话可恢复。

**长记忆 + 摘要压缩(架构题,答得深就拉开差距):**

挑战:LLM 上下文窗口有限(即使 128k token 也不能无限堆历史),且越长越贵越慢。

**分层记忆架构:**

```
┌─────────────────────────────────────────┐
│  1. 工作记忆(Working Memory)          │
│     - 最近 K 轮原文(K=5~10)          │
│     - 每次请求必带                      │
├─────────────────────────────────────────┤
│  2. 摘要记忆(Summary Memory)          │
│     - 历史对话压缩成几百字摘要          │
│     - 用 LLM 异步生成(每 N 轮触发)    │
├─────────────────────────────────────────┤
│  3. 向量记忆(Vector Memory / RAG)     │
│     - 关键事实切片向量化,存 pgvector   │
│     - 检索 Top-K 相关片段注入 prompt    │
├─────────────────────────────────────────┤
│  4. 结构化记忆(用户画像)              │
│     - 用户偏好、实体关系,存关系表      │
│     - 例:用户喜欢喝咖啡、过敏史        │
└─────────────────────────────────────────┘
```

**核心机制:**
- **触发摘要的时机**:总 token 超过阈值(如 2k)时,把最早的部分交给 LLM 摘要,原文丢弃。
- **向量记忆**:对话历史切片(按句/段)→ embedding(OpenAI/智谱 embedding API)→ 存 pgvector → 新对话时用当前 query 检索 top-k,塞进 prompt 上下文。Spring AI 提供 `VectorStore` 抽象。
- **结构化抽取**:LLM 调 function call 工具(`update_user_preference(k, v)`),把对话中暴露的长期事实写入用户画像表,后续对话直接查库注入。

**Spring AI 2.0 的 ChatMemory:**
- 提供 `InMemoryChatMemory`、`JdbcChatMemoryRepository`、`MessageWindowChatMemory`(窗口策略)、`MessageChatMemoryAdvisor`(自动注入历史)。
- 注意 2.0 的 breaking change:API 重构了(具体以官方 upgrade-notes 为准,不要凭 1.x 记忆)。

---

## Q15. Spring AI 2.0 ToolCallingAdvisor 的 breaking change

**1.x 的工具调用机制:**
- `ChatModel.generate()` 自己内部循环处理工具调用(模型说要调工具 → 框架在 ChatModel 内部执行 → 把结果喂回模型 → 继续)。
- 工具执行逻辑耦合在 ChatModel 里。

**2.0 的变化:**
- **工具执行从 ChatModel 中剥离**,ChatModel 只负责和 LLM 通信,返回 `ToolCall` 标记。
- 引入 **`ToolCallingAdvisor`**(属于 Advisor Chain,在 ChatModel 调用前后做拦截增强),在 Advisor 层负责:
  1. 检测响应里有没有 ToolCall。
  2. 调用对应的 `ToolCallback` 执行工具。
  3. 把工具结果塞回上下文,再次调用 ChatModel。
  4. 循环直到模型不再要调工具。
- 用法:`ChatClient.builder().defaultAdvisors(ToolCallingAdvisor.builder()...)`。

**为什么这么改(Spring 的设计动机):**
1. **单一职责**:ChatModel 专注协议通信(OpenAI、Anthropic 等不同 API),工具执行是通用逻辑,不该和具体实现耦合。
2. **可插拔**:用户可以自定义工具执行的拦截逻辑(日志、鉴权、参数校验、重试、超时)——这是 Advisor 链的天然优势。
3. **一致性**:和 RAG、Memory 等其他能力都走 Advisor 链,统一了扩展模型。ReAct / Function Calling / 自定义 Agent 都能在同一套机制下表达。
4. **支持更复杂场景**:比如工具调用失败后重试、工具调用做权限校验、工具调用打 trace,以前得 hack ChatModel,现在 Advisor 一把梭。

**实战追问:**
- **ReAct 是什么**:Reasoning + Acting,模型"思考要不要用工具 → 调工具 → 观察结果 → 再思考",ToolCallingAdvisor 的循环本质就是 ReAct 的简化实现。
- **工具结果怎么拼回上下文**:作为 `ToolResponseMessage` 放进对话历史,模型下一轮就能看到。
- **如何让模型知道有哪些工具**:工具描述通过 schema(JSON Schema)塞进 system prompt 或 OpenAI 的 `tools` 字段。

---

## 如何使用这份文档

1. **挑某道题深挖**——例如「你说三级缓存,那 prototype 作用域的循环依赖为什么解决不了?」
2. **质疑答案里的某点**——重新论证或承认遗漏。
3. **追问项目实战**——例如「你 AI Agent 项目里那个 ToolCallingAdvisor 实际怎么配的,贴代码」。
4. **要新题**——告诉我哪个方向你没底,我给你出连环深挖题。
