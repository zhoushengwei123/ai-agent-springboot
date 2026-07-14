param(
    [Parameter(Mandatory = $true)]
    [string]$ApiKey,

    [string]$RepoLocal = "C:\Users\dev\.m2\repository",

    [string]$Port = "8081",

    [string]$RerankProvider = "tei",

    [string]$TeiRerankBaseUrl = "http://127.0.0.1:8082",

    [string]$EmbeddingBaseUrl = "http://127.0.0.1:8080/v1",

    [string]$EmbeddingModel = "Qwen3.5-9B-Q8_0.gguf"
)

$env:LLM_CHAT_API_KEY = $ApiKey
$env:LLM_CHAT_BASE_URL = "https://api.z.ai/api/coding/paas/v4"
$env:LLM_CHAT_MODEL = "glm-5.2"

$env:LLM_EMBEDDING_API_KEY = "local"
$env:LLM_EMBEDDING_BASE_URL = $EmbeddingBaseUrl
$env:LLM_EMBEDDING_MODEL = $EmbeddingModel
$env:LLM_EMBEDDING_REQUEST_DIMENSIONS = "0"

$env:LLM_RAG_RERANK_PROVIDER = $RerankProvider
$env:TEI_RERANK_BASE_URL = $TeiRerankBaseUrl

mvn "-Dmaven.repo.local=$RepoLocal" spring-boot:run -o "-Dspring-boot.run.arguments=--server.port=$Port"
