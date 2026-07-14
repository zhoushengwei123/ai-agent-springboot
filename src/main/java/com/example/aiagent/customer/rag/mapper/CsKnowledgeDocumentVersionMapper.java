package com.example.aiagent.customer.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.rag.entity.CsKnowledgeDocumentVersionEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * {@code cs_knowledge_document_version} Mapper。
 *
 * <p>除了 BaseMapper，阶段 3 需要查询同一文档的最大版本号。
 * 版本号用于生成下一次 STAGING 版本，避免覆盖旧版本。</p>
 */
public interface CsKnowledgeDocumentVersionMapper extends BaseMapper<CsKnowledgeDocumentVersionEntity> {

    /**
     * 查询某文档在当前租户下的最大版本号。
     *
     * <p>tenantId 是租户边界；documentId 是文档主键。
     * 返回值为当前最大 version_no；如果没有版本返回 null。
     * 副作用：无，只读查询。</p>
     */
    @Select("""
            SELECT MAX(version_no)
            FROM cs_knowledge_document_version
            WHERE tenant_id = #{tenantId}
              AND document_id = #{documentId}
            """)
    Integer selectMaxVersionNo(@Param("tenantId") Long tenantId,
                               @Param("documentId") Long documentId);
}
