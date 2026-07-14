<#
.SYNOPSIS
    Validates GLM OpenAI-compatible usage fields and output token truncation.

.DESCRIPTION
    The script reports only protocol metadata (never the API key or response content).
    It reads the llm.chat block from the untracked local profile by default.
#>
[CmdletBinding()]
param(
    # A small value verifies length truncation; the production main path uses 2048.
    [ValidateRange(1, 4096)]
    [int]$MaxTokens = 128,

    # Overrides the model from the local profile, useful when validating a model upgrade.
    [string]$Model,

    # The local profile is untracked; the script never prints its API key.
    [string]$ConfigPath = 'src/main/resources/application-local.yml'
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if (-not (Test-Path -LiteralPath $ConfigPath)) {
    throw "Config file not found: $ConfigPath. Provide a local profile containing llm.chat credentials."
}

# Step 1: read only llm.chat, never the embedding configuration below it.
$lines = Get-Content -LiteralPath $ConfigPath
$chatStart = ($lines | Select-String -Pattern '^  chat:$' | Select-Object -First 1).LineNumber
$embeddingStart = ($lines | Select-String -Pattern '^  embedding:$' | Select-Object -First 1).LineNumber
if ($null -eq $chatStart -or $null -eq $embeddingStart -or $embeddingStart -le $chatStart) {
    throw "Unable to parse the llm.chat block from $ConfigPath."
}
$chatLines = $lines[($chatStart - 1)..($embeddingStart - 2)]

function Get-ChatConfigValue([string]$Name) {
    $match = $chatLines | Select-String -Pattern "^    $Name`:\s*(.+)$" | Select-Object -First 1
    if ($null -eq $match) {
        throw "llm.chat.$Name is not configured."
    }
    return $match.Matches.Groups[1].Value.Trim()
}

$apiKey = Get-ChatConfigValue 'api-key'
$baseUrl = (Get-ChatConfigValue 'base-url').TrimEnd('/')
$configuredModel = Get-ChatConfigValue 'model'
$targetModel = if ([string]::IsNullOrWhiteSpace($Model)) { $configuredModel } else { $Model }

# Step 2: send a minimal prompt. This probe does not change application configuration.
$body = @{
    model = $targetModel
    temperature = 0
    max_tokens = $MaxTokens
    messages = @(@{ role = 'user'; content = 'Reply with OK only.' })
} | ConvertTo-Json -Depth 8

# Step 3: expose protocol fields only; response content is intentionally not printed.
try {
    $response = Invoke-RestMethod -Method Post -Uri "$baseUrl/chat/completions" `
        -Headers @{ Authorization = "Bearer $apiKey"; 'Content-Type' = 'application/json' } `
        -Body $body -TimeoutSec 45
    $choice = @($response.choices)[0]
    $content = [string]$choice.message.content
    [PSCustomObject]@{
        HttpStatus = 200
        Model = $response.model
        FinishReason = $choice.finish_reason
        UsageFields = @($response.usage.PSObject.Properties.Name)
        PromptTokens = $response.usage.prompt_tokens
        CompletionTokens = $response.usage.completion_tokens
        TotalTokens = $response.usage.total_tokens
        CompletionReachedRequestedLimit = ($response.usage.completion_tokens -eq $MaxTokens)
        ContentCharacterCount = $content.Length
    } | ConvertTo-Json -Compress
} catch {
    # Do not print request headers or body on failure, so the API key remains secret.
    $status = if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { $null }
    [PSCustomObject]@{
        HttpStatus = $status
        ErrorType = $_.Exception.GetType().Name
        ErrorMessage = $_.Exception.Message
    } | ConvertTo-Json -Compress
    exit 1
}
