# Unified LLM Gateway

[![Gateway CI](https://github.com/saumyavarpe-ui/unified-llm-gateway/actions/workflows/ci.yml/badge.svg)](https://github.com/saumyavarpe-ui/unified-llm-gateway/actions/workflows/ci.yml)

A Java 17 portfolio prototype inspired by multi-provider gateways such as LiteLLM and Bifrost. One REST API, multiple model providers, and a lightweight browser playground. Independent AI-assisted demo; no employer code or data.

## Quick start (no API keys or Maven required)

Requires a JDK 17 or later. From this repository root on macOS/Linux:

```bash
export GATEWAY_KEY="$(openssl rand -hex 24)"
export MOCK_MODE=true
sh run.sh
```

Open http://127.0.0.1:8080 and enter the value of `GATEWAY_KEY` (retrieve privately in your terminal with `printf '%s\n' "$GATEWAY_KEY"`). Load models, select `mock/primary`, enter a prompt and send. To demonstrate failure recovery, select `mock/failing` as primary and `mock/backup` as fallback. All mock responses are labeled and no provider is contacted.

## API contract

| Method | Path | Authentication |
|---|---|---|
| GET | / | Browser playground, public |
| GET | /health | Liveness, public |
| GET | /v1/models | Gateway bearer key |
| POST | /v1/chat/completions | Gateway bearer key |
| GET | /metrics | Gateway bearer key |

```bash
curl -s http://127.0.0.1:8080/v1/chat/completions \
  -H "Authorization: Bearer $GATEWAY_KEY" \
  -H 'Content-Type: application/json' \
  -d '{"model":"mock/failing","messages":[{"role":"user","content":"Explain REST APIs"}],"max_tokens":256,"fallback_models":["mock/backup"]}'
```

The response uses an OpenAI-style chat completion envelope with an additional gateway field containing the requested model, attempts and mock flag. The response model identifies the actual route. The API supports text messages with system, user and assistant roles, a final user message, non-streaming output, max_tokens 1–2048 and up to two explicit fallback aliases. It is not a complete OpenAI API implementation; extra options, tools, multimodal messages and streaming are not supported. Finish reason is normalized to stop; usage is provider-reported when available, not a billing ledger.

## Live mode

Stop the mock server and set MOCK_MODE=false. Configure at least one provider using environment variables. Use an API model ID available to your provider account. Never put actual provider keys into the browser or Git repository.

| Alias | Environment variables | API |
|---|---|---|
| openai/chat | OPENAI_API_KEY, OPENAI_MODEL (default gpt-4o-mini) | Chat Completions |
| anthropic/chat | ANTHROPIC_API_KEY, ANTHROPIC_MODEL | Messages API (translated) |
| gemini/chat | GEMINI_API_KEY, GEMINI_MODEL | Google Gemini OpenAI-compatible endpoint |
| ollama/chat | OLLAMA_MODEL, OLLAMA_URL (optional, defaults to localhost:11434) | Ollama OpenAI-compatible endpoint |
| compatible/chat | COMPAT_BASE_URL, COMPAT_MODEL, COMPAT_API_KEY (optional) | OpenAI-compatible endpoint |

Set COMPAT_BASE_URL to the trusted provider's base URL including any /v1 path. Only an operator can configure upstream endpoints. For Ollama, start the local server and install the selected model first. Restart the gateway after changing environment variables. Cloud calls may incur charges. Mock mode and live mode are intentionally separate. Not every model accepts the same token parameter; verify model compatibility before use. This prototype configures one model per provider alias, not automatic discovery of every provider model.

## Architecture

```mermaid
flowchart TD
  A[Browser or API client] --> B[HTTP gateway]
  B --> C[Bearer authentication and request limits]
  C --> D[Model router]
  D --> E[OpenAI-compatible adapter]
  D --> F[Anthropic Messages adapter]
  D --> G[Mock adapter]
  E --> H[Configured upstream services]
  F --> I[Anthropic]
  D --> J[Metrics]
```

Java JDK HttpServer and HttpClient, with a small bounded JSON parser. No external runtime dependencies. A fixed worker pool and semaphore limit concurrent calls. A global fixed-window limiter permits 60 chat requests per minute. Upstream connection timeout is 5 seconds and individual request timeout is 25 seconds. On upstream 429/5xx or transport/response failure, the router tries the next explicitly selected alias; it does not fall back on authentication or other provider 4xx errors. At most three providers are attempted. Explicit fallback sends the same prompt to another provider; use only when authorized by your data handling policy. Timeouts can still result in upstream charges.

## Automated tests

Requires Python 3 (standard library only) and JDK 17+.

```bash
python3 tests/test_gateway.py
```

Tests compile the Java source, launch an isolated local process, exercise HTTP endpoints and shut down the process. GitHub Actions runs tests on pushes, pull requests, manual dispatch and daily schedule. No paid API key is needed. This is automated validation rather than a deployed continuously running service.

## Docker

```bash
docker build -t unified-llm-gateway .
docker run --rm -p 127.0.0.1:8080:8080 -e GATEWAY_KEY -e MOCK_MODE=true unified-llm-gateway
```

Export GATEWAY_KEY first. Pass other provider variables explicitly in live mode. The container runs as a non-root user. Docker runtime is not verified in the authoring environment.

## Security and limitations

- Store real provider credentials in environment variables or a managed secret store. No actual secrets are included. .env is ignored and not automatically loaded.
- The gateway uses a shared bearer key and loopback bind by default. It is not multi-tenant authentication. Use TLS, a trusted identity provider, per-tenant quotas and secure network boundaries before exposing it publicly.
- Prompts are forwarded to selected upstream providers; use synthetic inputs and review provider data handling. Prompt bodies and provider error bodies are not logged by the gateway.
- Metrics and rate limits are in-memory and reset on restart. No distributed quota, persistent history, exact cost accounting, circuit breaker, streaming, embeddings, tool calls, or production deployment is implemented.
- Local tests validate mock routing; live model responses, billing and provider compatibility require authorized credentials and separate smoke tests.

## References

- OpenAI Chat Completions: https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create
- Anthropic Messages: https://docs.anthropic.com/en/api/messages
- Gemini OpenAI compatibility: https://ai.google.dev/gemini-api/docs/openai
- Ollama OpenAI compatibility: https://docs.ollama.com/api/openai-compatibility
