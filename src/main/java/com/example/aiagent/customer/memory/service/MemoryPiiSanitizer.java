package com.example.aiagent.customer.memory.service;

import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.lang.reflect.Array;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 长期记忆 PII 脱敏器（阶段 G）。
 *
 * <p><b>职责</b>：在长期记忆事件写入 {@code cs_customer_memory_event} 之前，统一扫描
 * {@code content} 和 {@code contentJson}，识别手机号、身份证号、银行卡号、详细地址等高敏 PII，
 * 并把明文替换成 masked/hash 形式。它是写入门禁的一部分，而不是治理后台的事后补救。</p>
 *
 * <p><b>为什么在写入前做</b>：如果先把明文写进数据库，再靠后台任务清理，就会留下短暂但真实的
 * 明文落库窗口；embedding 也可能已经把明文编码进向量。写入前脱敏可以保证：数据库、召回 prompt、
 * 向量索引里都只出现脱敏后的文本。</p>
 *
 * <p><b>边界</b>：本类是规则版第一阶段，适合识别强格式化 PII。真实生产可继续接 DLP/NER 服务，
 * 但 Controller、Service、DB 字段协议无需变化。</p>
 */
@Service
public class MemoryPiiSanitizer {

    /** 无高敏 PII 时沿用项目原有 LOW，避免影响已有召回和治理逻辑。 */
    public static final String PII_LOW = "LOW";
    /** 命中手机号、身份证、银行卡、详细地址时标记 HIGH，后续由 purgeExpiredHighPii 物理清理。 */
    public static final String PII_HIGH = "HIGH";

    private static final String TYPE_PHONE = "PHONE";
    private static final String TYPE_ID_CARD = "ID_CARD";
    private static final String TYPE_BANK_CARD = "BANK_CARD";
    private static final String TYPE_ADDRESS = "ADDRESS";

    /**
     * HIGH PII 第一版保留 30 天。
     *
     * <p>这是学习项目的保守默认：足够做短期客服追溯，又能让过期清理端到端跑通。
     * 真实企业通常会把这个值配置化，并按数据类型/租户/法规地区区分。</p>
     */
    private static final int HIGH_PII_RETENTION_DAYS = 30;

    /** 中国大陆手机号，允许可选 +86/86 前缀和空格/短横。 */
    private static final Pattern PHONE_PATTERN =
            Pattern.compile("(?<!\\d)(?:\\+?86[- ]?)?1[3-9]\\d{9}(?!\\d)");
    /** 中国大陆 18 位身份证号，做基本生日位格式约束。 */
    private static final Pattern ID_CARD_PATTERN =
            Pattern.compile("(?<!\\d)\\d{6}(?:18|19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}[\\dXx](?!\\d)");
    /** 银行卡号通常 13-19 位，允许中间有空格或短横；身份证会先被替换，避免重复命中。 */
    private static final Pattern BANK_CARD_PATTERN =
            Pattern.compile("(?<!\\d)(?:\\d[ -]?){13,19}(?!\\d)");
    /**
     * 自然语言中的地址片段。
     *
     * <p>只识别带“地址/住址/收货地址”等显式前缀的文本，宁可保守一点，避免把普通中文句子误判为地址。</p>
     */
    private static final Pattern ADDRESS_PATTERN =
            Pattern.compile("((?:收货地址|详细地址|联系地址|地址|住址)[：:=为是\\s]*)([\\u4e00-\\u9fa5A-Za-z0-9#\\-－—（）()号栋幢单元室楼路街道小区村弄巷省市区县镇]{8,})");

    /**
     * 脱敏后的长期记忆写入结果。
     *
     * @param content     脱敏后的自然语言内容
     * @param contentJson 脱敏后的结构化 JSON Map，敏感字段只保留 masked/hash
     * @param piiLevel    LOW 或 HIGH
     * @param expiresAt   HIGH PII 的过期时间；LOW 为 null
     * @param findings    命中的 PII 摘要，不含明文
     */
    public record SanitizedMemory(String content,
                                  Map<String, Object> contentJson,
                                  String piiLevel,
                                  LocalDateTime expiresAt,
                                  List<PiiFinding> findings) {
    }

    /**
     * PII 命中摘要。
     *
     * <p>注意这里不保存 rawValue，只保存 masked 和 sha256。这样即便 content_json 被导出，
     * 也不会把原始手机号/身份证/银行卡/地址带出去。</p>
     */
    public record PiiFinding(String type, String location, String masked, String sha256) {
    }

    private record SanitizedText(String value, boolean hasPii, List<String> types) {
    }

    /**
     * 对长期记忆事件做写入前 PII 清洗。
     *
     * @param content     人可读事件描述
     * @param contentJson 结构化事件内容
     * @param now         当前时间，由调用方传入，保证 createdAt/expiresAt 在同一次写入里时间一致
     * @return 脱敏、分级、过期时间计算后的结果
     */
    public SanitizedMemory sanitize(String content, Map<String, Object> contentJson, LocalDateTime now) {
        List<PiiFinding> findings = new ArrayList<>();

        // 第 1 步：先清洗自然语言 content。embedding 也会使用这个脱敏后的版本，避免明文进入向量。
        SanitizedText sanitizedContent = sanitizeText(content == null ? "" : content, "content", findings);

        // 第 2 步：递归清洗 contentJson。敏感字段替换成 {masked, sha256, piiTypes}，不保留 raw。
        Map<String, Object> sanitizedJson = sanitizeJsonMap(contentJson, "contentJson", findings);

        // 第 3 步：按命中结果定级。当前阶段命中的四类都按 HIGH 处理；未命中沿用 LOW。
        String piiLevel = findings.isEmpty() ? PII_LOW : PII_HIGH;
        LocalDateTime expiresAt = PII_HIGH.equals(piiLevel) ? now.plusDays(HIGH_PII_RETENTION_DAYS) : null;

        // 第 4 步：把脱敏摘要也放进 contentJson，方便治理面板看到“为什么这条被标成 HIGH”。
        // 摘要不含明文，只含类型、位置、masked、hash。
        if (!findings.isEmpty()) {
            Map<String, Object> piiSummary = new LinkedHashMap<>();
            piiSummary.put("level", piiLevel);
            piiSummary.put("retentionDays", HIGH_PII_RETENTION_DAYS);
            piiSummary.put("expiresAt", expiresAt.toString());
            piiSummary.put("findings", findings.stream().map(this::findingToMap).toList());
            sanitizedJson.put("_pii", piiSummary);
        }

        return new SanitizedMemory(
                sanitizedContent.value(),
                sanitizedJson,
                piiLevel,
                expiresAt,
                List.copyOf(findings)
        );
    }

    /**
     * 递归清洗 JSON Map。
     */
    private Map<String, Object> sanitizeJsonMap(Map<String, Object> contentJson,
                                                String path,
                                                List<PiiFinding> findings) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (contentJson == null || contentJson.isEmpty()) {
            return result;
        }
        for (Map.Entry<String, Object> entry : contentJson.entrySet()) {
            String key = entry.getKey();
            String childPath = path + "." + key;
            result.put(key, sanitizeJsonValue(entry.getValue(), childPath, key, findings));
        }
        return result;
    }

    /**
     * 递归清洗 JSON 值。
     *
     * <p>如果 key 本身就表示敏感字段（如 phone/address/idCard/bankCard），即使 value 格式不完全匹配，
     * 也按高敏字段处理，避免“字段名已暴露语义但值未命中正则”的漏网情况。</p>
     */
    @SuppressWarnings("unchecked")
    private Object sanitizeJsonValue(Object value, String path, String key, List<PiiFinding> findings) {
        if (value == null) {
            return null;
        }

        String typeByKey = sensitiveTypeByKey(key);
        if (typeByKey != null) {
            return sensitiveJsonValue(String.valueOf(value), typeByKey, path, findings);
        }

        if (value instanceof Map<?, ?> map) {
            Map<String, Object> nested = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String childKey = String.valueOf(entry.getKey());
                nested.put(childKey, sanitizeJsonValue(entry.getValue(), path + "." + childKey, childKey, findings));
            }
            return nested;
        }

        if (value instanceof Collection<?> collection) {
            List<Object> list = new ArrayList<>(collection.size());
            int index = 0;
            for (Object item : collection) {
                list.add(sanitizeJsonValue(item, path + "[" + index + "]", null, findings));
                index++;
            }
            return list;
        }

        if (value.getClass().isArray()) {
            int length = Array.getLength(value);
            List<Object> list = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                list.add(sanitizeJsonValue(Array.get(value, i), path + "[" + i + "]", null, findings));
            }
            return list;
        }

        if (value instanceof String stringValue) {
            int before = findings.size();
            SanitizedText sanitizedText = sanitizeText(stringValue, path, findings);
            if (sanitizedText.hasPii()) {
                Map<String, Object> masked = new LinkedHashMap<>();
                masked.put("masked", sanitizedText.value());
                masked.put("sha256", sha256(stringValue));
                masked.put("piiTypes", sanitizedText.types());
                return masked;
            }
            return sanitizedText.value();
        }

        return value;
    }

    /**
     * 清洗普通文本，按“手机号 -> 身份证 -> 银行卡 -> 地址”顺序替换。
     */
    private SanitizedText sanitizeText(String input, String location, List<PiiFinding> findings) {
        if (!StringUtils.hasText(input)) {
            return new SanitizedText(input == null ? "" : input, false, List.of());
        }

        Set<String> types = new LinkedHashSet<>();
        TextReplaceResult phoneResult = replaceSimplePattern(input, PHONE_PATTERN, TYPE_PHONE, location);
        types.addAll(phoneResult.types());

        TextReplaceResult idResult = replaceSimplePattern(phoneResult.value(), ID_CARD_PATTERN, TYPE_ID_CARD, location);
        types.addAll(idResult.types());

        TextReplaceResult bankResult = replaceSimplePattern(idResult.value(), BANK_CARD_PATTERN, TYPE_BANK_CARD, location);
        types.addAll(bankResult.types());

        TextReplaceResult addressResult = replaceAddressPattern(bankResult.value(), location);
        types.addAll(addressResult.types());

        findings.addAll(phoneResult.findings());
        findings.addAll(idResult.findings());
        findings.addAll(bankResult.findings());
        findings.addAll(addressResult.findings());

        return new SanitizedText(addressResult.value(), !types.isEmpty(), List.copyOf(types));
    }

    private record TextReplaceResult(String value, List<String> types, List<PiiFinding> findings) {
    }

    /**
     * 替换手机号/身份证/银行卡这类“命中整体就是敏感值”的模式。
     */
    private TextReplaceResult replaceSimplePattern(String input, Pattern pattern, String type, String location) {
        Matcher matcher = pattern.matcher(input);
        StringBuilder output = new StringBuilder();
        List<PiiFinding> findings = new ArrayList<>();
        Set<String> types = new LinkedHashSet<>();
        int last = 0;
        while (matcher.find()) {
            String raw = matcher.group();
            if (TYPE_BANK_CARD.equals(type) && !isLikelyBankCard(raw)) {
                continue;
            }
            String masked = maskValue(type, raw);
            output.append(input, last, matcher.start());
            output.append(masked);
            last = matcher.end();
            findings.add(new PiiFinding(type, location, masked, sha256(raw)));
            types.add(type);
        }
        if (findings.isEmpty()) {
            return new TextReplaceResult(input, List.of(), List.of());
        }
        output.append(input.substring(last));
        return new TextReplaceResult(output.toString(), List.copyOf(types), List.copyOf(findings));
    }

    /**
     * 替换带“地址/住址/收货地址”前缀的地址片段，并保留前缀，方便人读。
     */
    private TextReplaceResult replaceAddressPattern(String input, String location) {
        Matcher matcher = ADDRESS_PATTERN.matcher(input);
        StringBuilder output = new StringBuilder();
        List<PiiFinding> findings = new ArrayList<>();
        int last = 0;
        while (matcher.find()) {
            String rawAddress = matcher.group(2);
            String masked = maskValue(TYPE_ADDRESS, rawAddress);
            output.append(input, last, matcher.start(2));
            output.append(masked);
            last = matcher.end(2);
            findings.add(new PiiFinding(TYPE_ADDRESS, location, masked, sha256(rawAddress)));
        }
        if (findings.isEmpty()) {
            return new TextReplaceResult(input, List.of(), List.of());
        }
        output.append(input.substring(last));
        return new TextReplaceResult(output.toString(), List.of(TYPE_ADDRESS), List.copyOf(findings));
    }

    /**
     * 根据 JSON 字段名判断敏感类型。
     */
    private String sensitiveTypeByKey(String key) {
        if (!StringUtils.hasText(key)) {
            return null;
        }
        String normalized = key.toLowerCase(Locale.ROOT);
        if (normalized.contains("phone") || normalized.contains("mobile") || normalized.contains("tel")
                || key.contains("手机") || key.contains("电话")) {
            return TYPE_PHONE;
        }
        if (normalized.contains("idcard") || normalized.contains("id_card") || normalized.contains("identity")
                || key.contains("身份证")) {
            return TYPE_ID_CARD;
        }
        if (normalized.contains("bankcard") || normalized.contains("bank_card")
                || normalized.contains("cardno") || normalized.contains("card_no")
                || key.contains("银行卡")) {
            return TYPE_BANK_CARD;
        }
        if (normalized.contains("address") || normalized.contains("addr")
                || key.contains("地址") || key.contains("住址")) {
            return TYPE_ADDRESS;
        }
        return null;
    }

    private Map<String, Object> sensitiveJsonValue(String raw, String type, String location, List<PiiFinding> findings) {
        String masked = maskValue(type, raw);
        String hash = sha256(raw);
        findings.add(new PiiFinding(type, location, masked, hash));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("masked", masked);
        result.put("sha256", hash);
        result.put("piiTypes", List.of(type));
        return result;
    }

    /**
     * 银行卡二次过滤，避免过短数字串或已经被脱敏的字符串误判。
     */
    private boolean isLikelyBankCard(String raw) {
        String digits = onlyDigits(raw);
        return digits.length() >= 13 && digits.length() <= 19;
    }

    private String maskValue(String type, String raw) {
        String digits = onlyDigits(raw);
        return switch (type) {
            case TYPE_PHONE -> maskPhone(digits);
            case TYPE_ID_CARD -> maskIdCard(raw);
            case TYPE_BANK_CARD -> maskBankCard(digits);
            case TYPE_ADDRESS -> "[地址已脱敏]";
            default -> "[PII已脱敏]";
        };
    }

    private String maskPhone(String digits) {
        String normalized = digits.length() > 11 && digits.startsWith("86") ? digits.substring(2) : digits;
        if (normalized.length() < 7) {
            return "[手机号已脱敏]";
        }
        return normalized.substring(0, 3) + "****" + normalized.substring(normalized.length() - 4);
    }

    private String maskIdCard(String raw) {
        String normalized = raw.replaceAll("\\s", "").toUpperCase(Locale.ROOT);
        if (normalized.length() < 10) {
            return "[身份证已脱敏]";
        }
        return normalized.substring(0, 6) + "********" + normalized.substring(normalized.length() - 4);
    }

    private String maskBankCard(String digits) {
        if (digits.length() < 10) {
            return "[银行卡已脱敏]";
        }
        return digits.substring(0, 6) + "******" + digits.substring(digits.length() - 4);
    }

    private String onlyDigits(String raw) {
        return raw == null ? "" : raw.replaceAll("\\D", "");
    }

    private Map<String, Object> findingToMap(PiiFinding finding) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", finding.type());
        item.put("location", finding.location());
        item.put("masked", finding.masked());
        item.put("sha256", finding.sha256());
        return item;
    }

    private String sha256(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((raw == null ? "" : raw).getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                builder.append(String.format("%02x", b));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the JDK", e);
        }
    }
}
