FROM docker.elastic.co/elasticsearch/elasticsearch:8.11.3

# 阶段 3 RAG 增强使用 Elasticsearch 做中文关键词召回。
# IK 插件版本必须和 Elasticsearch 版本完全一致，否则容器启动时会拒绝加载插件。
RUN elasticsearch-plugin install --batch \
    https://get.infini.cloud/elasticsearch/analysis-ik/8.11.3
