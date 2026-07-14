package com.example.aiagent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.pgmapper.PgKnowledgeChunkMapper;
import com.example.aiagent.pgmapper.PgKnowledgeDocumentMapper;
import com.example.aiagent.pgmapper.dto.HalfvecCodec;
import com.example.aiagent.pgmapper.entity.PgKnowledgeChunkEntity;
import com.example.aiagent.pgmapper.entity.PgKnowledgeDocumentEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识库管理服务（PG 版，步骤 4 迁移）。
 *
 * <h3>这个 Service 的定位</h3>
 * "一键初始化教学数据"——把硬编码的 14 段公司制度文本切片、向量化、写入 PostgreSQL。
 * 不用每次手动上传文档就能让 RAG 跑起来。
 *
 * <h3>步骤 4 迁移前后的区别</h3>
 * <pre>
 *   迁移前（第四阶段）：写入 MySQL 的 knowledge_chunk.embedding_json（LONGTEXT 存 JSON 字符串）
 *   迁移后（第五阶段）：写入 PostgreSQL 的 knowledge_chunk.embedding（halfvec(4000) 原生类型）
 *
 *   迁移前：向量维度 5120（模型原始输出）
 *   迁移后：向量维度 4000（截断后存储维度）
 * </pre>
 *
 * <h3>为什么保留这个 Service 而不是只靠上传</h3>
 * 上传链路（KnowledgeUploadService）需要 Tika 解析、清洗、切分，依赖外部文件。
 * 这个 Service 用硬编码数据，一键跑通，适合：
 * <ul>
 *   <li>快速验证 RAG 链路是否正常（不用准备测试文档）</li>
 *   <li>单元测试/集成测试的固定数据集</li>
 *   <li>新人 onboarding 的"能跑的 demo"</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeBaseService {

    private final PgKnowledgeDocumentMapper documentMapper;
    private final PgKnowledgeChunkMapper chunkMapper;
    private final EmbeddingService embeddingService;

    /**
     * 公司员工手册文本（14 段，覆盖常见制度问题）。
     *
     * 每个条目就是一个 chunk（手动切片，不经过 RecursiveCharacterTextSplitter）。
     * 这样初始化的 chunk 语义完整、可控，适合做 RAG 阈值调优的基准数据。
     */
    private static final List<Map<String, String>> COMPANY_POLICY_CHUNKS = Arrays.asList(
            Map.of("title", "考勤制度-工作时间",
                    "content", "公司实行标准工时制，工作时间为每周一至周五，每天 8 小时。" +
                            "上午 9:00 - 12:00，下午 13:30 - 18:30。午休时间为 12:00 - 13:30。" +
                            "员工应在规定工作时间内完成工作任务。如因项目需要加班，需提前在 OA 系统提交加班申请，经部门主管审批后方可执行。"),

            Map.of("title", "考勤制度-迟到早退",
                    "content", "迟到定义：上班打卡时间晚于 9:00 即为迟到。" +
                            "早退定义：下班打卡时间早于 18:30 即为早退。" +
                            "每月迟到或早退累计不超过 3 次给予口头提醒，超过 3 次每次扣除当月绩效工资 50 元。" +
                            "单次迟到超过 30 分钟视为旷工半天。连续旷工 3 天或累计旷工 5 天，公司有权解除劳动合同。"),

            Map.of("title", "考勤制度-打卡要求",
                    "content", "员工每天需打卡两次：上班打卡和下班打卡。打卡方式支持指纹打卡和人脸识别打卡。" +
                            "办公区域一楼大厅设有打卡机。忘记打卡需在当天内填写补卡申请，经部门主管审批后生效。" +
                            "每人每月最多补卡 3 次。出差人员需在 OA 系统提交出差申请，出差期间免打卡。"),

            Map.of("title", "请假制度-年假",
                    "content", "正式员工入职满一年后可享受带薪年假。年假天数根据工龄确定：" +
                            "工作满 1 年不满 5 年，年假 5 天；工作满 5 年不满 10 年，年假 10 天；" +
                            "工作满 10 年及以上，年假 15 天。年假可分次使用，每次最少休 0.5 天。" +
                            "年假当年未休完可顺延至次年第一季度，逾期未休自动作废。年假期间工资照常发放。"),

            Map.of("title", "请假制度-病假与事假",
                    "content", "病假：员工因患病或非因工受伤需要休息的，凭医院开具的病假证明申请病假。" +
                            "病假工资按当地最低工资标准的 80% 发放。全年病假累计不超过 30 天。" +
                            "事假：员工因个人事务需要请假的，提前在 OA 系统提交事假申请。" +
                            "事假期间不计发工资。单次事假不超过 5 天，全年事假累计不超过 15 天。" +
                            "超过规定天数需经总经理特批。"),

            Map.of("title", "请假制度-审批流程",
                    "content", "请假审批流程：1 天以内（含 1 天）由直接主管审批；" +
                            "1 天以上 3 天以内（含 3 天）由部门经理审批；3 天以上由分管副总审批。" +
                            "所有请假需提前在 OA 系统提交申请，紧急情况可先电话请假，事后 24 小时内补交申请。" +
                            "未经批准擅自离岗的，按旷工处理。"),

            Map.of("title", "薪酬福利-工资发放",
                    "content", "公司每月 15 日发放上一个自然月的工资。如遇节假日则提前至最近的工作日发放。" +
                            "工资由基本工资、岗位工资、绩效工资和各项补贴组成。" +
                            "绩效工资根据月度绩效考核结果浮动，考核分为 S/A/B/C 四个等级，" +
                            "分别对应绩效工资的 120%/100%/80%/50%。工资发放形式为银行转账。"),

            Map.of("title", "薪酬福利-社保公积金",
                    "content", "公司依法为所有正式员工缴纳五险一金，包括养老保险、医疗保险、失业保险、" +
                            "工伤保险、生育保险和住房公积金。五险一金缴纳基数为员工本人上年度月平均工资。" +
                            "新入职员工以首月工资为缴纳基数。公积金缴纳比例为：个人 12%，公司 12%。" +
                            "每月五险一金个人缴纳部分从工资中代扣。"),

            Map.of("title", "报销制度-差旅报销",
                    "content", "出差产生的交通费、住宿费、餐饮费可申请差旅报销。" +
                            "交通费标准：飞机经济舱、火车二等座、高铁二等座。特殊情况需升级舱位的，需提前申请特批。" +
                            "住宿费标准：一线城市每晚不超过 500 元，其他城市每晚不超过 350 元。" +
                            "餐饮补贴：一线城市每天 100 元，其他城市每天 80 元。" +
                            "差旅费用需在出差结束后 7 个工作日内提交报销单，逾期不予受理。"),

            Map.of("title", "报销制度-报销审批",
                    "content", "报销审批流程：金额 500 元以内由直接主管审批；500 元以上 2000 元以内由部门经理审批；" +
                            "2000 元以上由财务总监审批。所有报销需附原始发票或电子发票。" +
                            "报销款在审批通过后 5 个工作日内打入员工工资卡。" +
                            "虚假报销一经查实，按公司纪律处分规定处理，严重者予以辞退。"),

            Map.of("title", "培训发展-内训课程",
                    "content", "公司每月组织不少于 2 次内部培训课程，涵盖技术能力、项目管理、职业素养等方向。" +
                            "内训课程由公司内部讲师或邀请外部专家授课。员工可根据岗位需求和个人发展计划自由报名参加。" +
                            "每人每季度至少参加 2 次内训课程，培训出勤情况纳入年度绩效考核。"),

            Map.of("title", "培训发展-外训申请",
                    "content", "员工因工作需要参加外部培训或认证考试的，可向部门经理提交外训申请。" +
                            "外训费用由公司承担，但培训费用超过 5000 元的需签订培训服务协议，" +
                            "约定培训后服务期限。培训后服务期内离职的，需按比例退还培训费用。" +
                            "通过认证考试的员工，公司额外奖励考试费用 50% 的学习津贴。"),

            Map.of("title", "IT制度-设备申领",
                    "content", "新入职员工由 IT 部门统一配备办公电脑和办公用品。" +
                            "开发岗位配备笔记本电脑（MacBook Pro 或 ThinkPad），" +
                            "非开发岗位配备台式机或轻薄笔记本。显示器、键盘、鼠标等外设可在 OA 系统申请。" +
                            "设备出现故障请联系 IT 部门，联系电话分机 8000。非人为损坏的维修费用由公司承担。"),

            Map.of("title", "IT制度-网络安全",
                    "content", "员工办公电脑必须安装公司统一的杀毒软件，并保持实时更新。" +
                            "禁止在办公电脑上安装未经 IT 部门审核的软件。VPN 账号仅限本人使用，严禁借用或共享。" +
                            "密码策略：所有系统密码长度不少于 8 位，需包含大小写字母和数字，每 90 天强制更换一次。" +
                            "发现账号异常应立即联系 IT 部门处理。违反网络安全规定造成损失的，由当事人承担相应责任。")
    );

    /**
     * 初始化知识库数据（PG + pgvector 版）。
     *
     * <h3>流程</h3>
     * <ol>
     *   <li>幂等性检查：已有数据先清理</li>
     *   <li>创建文档记录（knowledge_document）</li>
     *   <li>逐 chunk：insert 入库 → Embedding（截断到 4000 维）→ UPDATE 向量字段</li>
     * </ol>
     *
     * <h3>注意</h3>
     * 会调用 14 次 Embedding API，约需 30-60 秒（取决于模型速度）。
     *
     * @return 初始化结果统计
     */
    public Map<String, Object> initializeKnowledgeBase() {
        // 1. 幂等性：已有 chunk 数据先清理（PG 版，delete null wrapper 表示全表删）
        long existingChunks = chunkMapper.selectCount(null);
        if (existingChunks > 0) {
            log.info("知识库已有 {} 条 chunk 数据，先清理后重新初始化", existingChunks);
            chunkMapper.delete(null);
            documentMapper.delete(null);
        }

        // 2. 创建文档记录（PG 版带企业字段）
        PgKnowledgeDocumentEntity document = new PgKnowledgeDocumentEntity();
        document.setTitle("公司员工手册（示例）");
        document.setSourceType("manual");
        document.setStatus("VECTORIZING");
        document.setChunkCount(COMPANY_POLICY_CHUNKS.size());
        document.setCreatedAt(LocalDateTime.now());
        document.setUpdatedAt(LocalDateTime.now());
        documentMapper.insert(document);
        log.info("创建文档记录，ID: {}", document.getId());

        // 3. 逐 chunk：insert + 向量化
        int successCount = 0;
        int failCount = 0;
        int dimension = 0;

        for (int i = 0; i < COMPANY_POLICY_CHUNKS.size(); i++) {
            Map<String, String> chunkData = COMPANY_POLICY_CHUNKS.get(i);
            String content = chunkData.get("content");
            String title = chunkData.get("title");

            try {
                // 3a. insert chunk（embedding 先留空）
                PgKnowledgeChunkEntity chunk = new PgKnowledgeChunkEntity();
                chunk.setDocumentId(document.getId());
                chunk.setContent(content);
                chunk.setChunkIndex(i);
                chunk.setSource(document.getTitle() + " - " + title);
                chunk.setCharCount(content.length());
                chunk.setStatus("active");
                chunk.setCreatedAt(LocalDateTime.now());
                chunkMapper.insert(chunk);

                // 3b. 向量化（截断到 4000 维）+ UPDATE 回 embedding 字段
                float[] vector = embeddingService.embedForStorage(content);
                dimension = vector.length;
                String halfvecStr = HalfvecCodec.encode(vector);
                chunkMapper.updateEmbedding(chunk.getId(), halfvecStr);

                successCount++;
                log.info("chunk {}/{} 初始化成功：{}", i + 1, COMPANY_POLICY_CHUNKS.size(), title);

            } catch (Exception e) {
                failCount++;
                log.error("chunk {}/{} 初始化失败：{}", i + 1, COMPANY_POLICY_CHUNKS.size(), title, e);
            }
        }

        // 4. 更新文档状态为 READY
        document.setStatus(failCount == 0 ? "READY" : "PARTIAL");
        document.setUpdatedAt(LocalDateTime.now());
        documentMapper.updateById(document);

        log.info("知识库初始化完成，成功: {}, 失败: {}, 向量维度: {}", successCount, failCount, dimension);

        // 用 LinkedHashMap 保证 JSON 字段顺序稳定（前端/调试友好）
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalChunks", COMPANY_POLICY_CHUNKS.size());
        result.put("successCount", successCount);
        result.put("failCount", failCount);
        result.put("dimension", dimension);
        result.put("documentId", document.getId());
        result.put("storage", "pgvector halfvec(" + dimension + ")");
        return result;
    }

    /**
     * 查询所有 chunk（不含向量，太长了）。
     */
    public List<PgKnowledgeChunkEntity> listAllChunks() {
        LambdaQueryWrapper<PgKnowledgeChunkEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.select(PgKnowledgeChunkEntity::getId, PgKnowledgeChunkEntity::getDocumentId,
                        PgKnowledgeChunkEntity::getContent, PgKnowledgeChunkEntity::getChunkIndex,
                        PgKnowledgeChunkEntity::getSource, PgKnowledgeChunkEntity::getCharCount,
                        PgKnowledgeChunkEntity::getStatus, PgKnowledgeChunkEntity::getCreatedAt)
                .eq(PgKnowledgeChunkEntity::getStatus, "active")
                .orderByAsc(PgKnowledgeChunkEntity::getDocumentId, PgKnowledgeChunkEntity::getChunkIndex);
        return chunkMapper.selectList(wrapper);
    }

    /**
     * 查询单个 chunk 详情（含向量）。
     */
    public PgKnowledgeChunkEntity getChunkDetail(Long id) {
        return chunkMapper.selectById(id);
    }
}
