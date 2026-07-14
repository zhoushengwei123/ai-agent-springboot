/**
 * 知识空间 Store（本地缓存）
 * ====================================================================
 * 背景：后端阶段 3 的 RAG Controller 只提供了 createSpace / importTextDocument /
 *      chat 三个接口，**没有“列出知识空间”接口**。
 *      但 RAG 调试台和知识库管理页都需要“选择一个已存在的空间”，
 *      没有列表接口就无法选择。
 *
 * 解决思路：前端在 localStorage 里维护一个“已创建空间”的本地缓存。
 *   - 创建空间成功后写入缓存。
 *   - 知识库管理页 / RAG 调试台从这里读可选空间。
 *   - 持久化到 localStorage，刷新不丢。
 *
 * 局限：这是前端侧的妥协方案。多端/多浏览器不同步，
 *      生产环境应由后端补充 GET /spaces 接口。本缓存在接口就绪后可直接替换。
 * ====================================================================
 */
import { defineStore } from 'pinia'
import { ref } from 'vue'
import type { KnowledgeSpace } from '@/types/rag'

export const useKnowledgeStore = defineStore(
  'knowledge',
  () => {
    /** 已创建（或已知）的知识空间列表 */
    const spaces = ref<KnowledgeSpace[]>([])

    /** 新增一个空间到缓存（创建成功后调用）。幂等：同 id 不重复加。 */
    function addSpace(space: KnowledgeSpace): void {
      if (!spaces.value.some((s) => s.id === space.id)) {
        spaces.value.push(space)
      }
    }

    /** 手动覆盖整个列表（比如批量预置已知空间时）。 */
    function setSpaces(list: KnowledgeSpace[]): void {
      spaces.value = list
    }

    /** 按 id 查空间。 */
    function findById(id: number): KnowledgeSpace | undefined {
      return spaces.value.find((s) => s.id === id)
    }

    /** 仅保留当前租户下的空间（多租户隔离）。 */
    function filterByTenant(tenantId: number): KnowledgeSpace[] {
      return spaces.value.filter((s) => s.tenantId === tenantId)
    }

    return {
      spaces,
      addSpace,
      setSpaces,
      findById,
      filterByTenant,
    }
  },
  {
    // 持久化到 localStorage，刷新后空间列表仍在。
    persist: {
      key: 'cs-knowledge-spaces',
    },
  },
)
