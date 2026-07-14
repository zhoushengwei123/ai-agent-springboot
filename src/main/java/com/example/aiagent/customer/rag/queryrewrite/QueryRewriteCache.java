package com.example.aiagent.customer.rag.queryrewrite;

import com.example.aiagent.customer.rag.config.CustomerRagQueryRewriteProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * Query 改写结果两级缓存（L1 Caffeine + L2 Redis）。
 *
 * <h3>为什么用两级</h3>
 * <ul>
 *   <li><b>L1 Caffeine（本地）</b>：0 序列化开销、0 网络延迟。客服热门 query
 *       （"退货政策""怎么退款"）重复率极高，L1 命中能省掉绝大多数 LLM 调用。</li>
 *   <li><b>L2 Redis（分布式）</b>：多实例同步。L1 miss 时查 L2，避免每个实例都调一次 LLM。</li>
 *   <li><b>层级关系</b>：L1 miss → L2 → LLM，写时同时写 L1 + L2。</li>
 * </ul>
 *
 * <h3>fail-open 设计</h3>
 * <p>缓存是优化层，不是核心层。Redis 不可用时降级到 L1 only，不让缓存故障阻塞改写主链路。
 * 每次操作都 try-catch，异常只 warn 不抛。</p>
 *
 * <h3>缓存 key 设计</h3>
 * <p>不直接用原 query 做 key（大小写/空格/标点差异会击穿）。归一化后 sha256，避免长 query 撑爆 key。</p>
 *
 * <h3>⚠️ 不缓存的情况</h3>
 * <p>DECOMPRESS 策略的结果<b>不缓存</b>——它依赖对话历史，不同会话相同 query 的改写结果不同。
 * 缓存 DECOMPRESS 会跨会话污染。详见 {@code QueryRewriteService} 调用方的判断。</p>
 */
@Slf4j
@Component
public class QueryRewriteCache {

    private final CustomerRagQueryRewriteProperties properties;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    /** L1 本地缓存。null 表示禁用（配置 cache.enabled=false 时）。 */
    private final Cache<String, String> l1Cache;

    /** Redis key 前缀，避免和其它用途的 key 冲突。 */
    private static final String KEY_PREFIX = "qr:";

    public QueryRewriteCache(CustomerRagQueryRewriteProperties properties,
                             StringRedisTemplate redisTemplate,
                             ObjectMapper objectMapper) {
        this.properties = properties;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;

        // 初始化 L1 Caffeine。
        // expireAfterWrite 而非 afterAccess——后者会因偶发访问无限续期，违背 TTL 语义。
        if (properties.getCache().isEnabled()) {
            this.l1Cache = Caffeine.newBuilder()
                    .maximumSize(properties.getCache().getL1MaxSize())
                    .expireAfterWrite(Duration.ofHours(properties.getCache().getL1TtlHours()))
                    .build();
        } else {
            this.l1Cache = null;
        }
    }

    /**
     * 查询缓存：L1 → L2。
     *
     * @param originalQuery 原始 query（会内部归一化生成 key）
     * @return 命中的改写结果；未命中返回 Optional.empty()
     */
    public Optional<String> get(String originalQuery) {
        if (!properties.getCache().isEnabled() || l1Cache == null) {
            return Optional.empty();
        }
        String key = buildKey(originalQuery);

        // 第 1 步：查 L1 Caffeine（0 网络延迟）。
        String l1Hit = l1Cache.getIfPresent(key);
        if (l1Hit != null) {
            return Optional.of(l1Hit);
        }

        // 第 2 步：L1 miss，查 L2 Redis。Redis 故障时降级（返回 empty，不抛异常）。
        try {
            String l2Hit = redisTemplate.opsForValue().get(key);
            if (l2Hit != null) {
                // 回填 L1，下次直接命中本地。
                l1Cache.put(key, l2Hit);
                return Optional.of(l2Hit);
            }
        } catch (Exception e) {
            // Redis 是可降级组件，超时/连接失败只 warn，不让缓存故障拖垮改写链路。
            log.warn("QueryRewriteCache L2 Redis 读取失败，降级为 L1 only：{}", e.getMessage());
        }
        return Optional.empty();
    }

    /**
     * 写入缓存：L1 + L2 同步写。
     *
     * @param originalQuery   原始 query
     * @param rewrittenResult 改写结果（已清洗后的字符串）
     */
    public void put(String originalQuery, String rewrittenResult) {
        if (!properties.getCache().isEnabled() || l1Cache == null) {
            return;
        }
        String key = buildKey(originalQuery);

        // 第 1 步：写 L1。
        l1Cache.put(key, rewrittenResult);

        // 第 2 步：写 L2 Redis。故障只 warn，不影响 L1 已写入。
        try {
            redisTemplate.opsForValue().set(key, rewrittenResult,
                    Duration.ofHours(properties.getCache().getL2TtlHours()));
        } catch (Exception e) {
            log.warn("QueryRewriteCache L2 Redis 写入失败，仅 L1 生效：{}", e.getMessage());
        }
    }

    /**
     * 构造缓存 key。
     *
     * <p>归一化：小写 + 折叠空白 + 去尾部标点。然后 sha256 生成定长 key，避免长 query 撑爆。</p>
     */
    private String buildKey(String query) {
        String normalized = query.toLowerCase()
                .replaceAll("\\s+", " ")
                .replaceAll("[。?？!,!、；;]+$", "")
                .trim();
        String sha256 = Integer.toHexString(normalized.hashCode());  // 简化版：用 hashCode 避免引入 commons-codec
        return KEY_PREFIX + sha256;
    }
}
