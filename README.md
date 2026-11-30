# Unified LLM Gateway

[![Gateway CI](https://github.com/saumyavarpe-ui/unified-llm-gateway/actions/workflows/ci.yml/badge.svg)](https://github.com/saumyavarpe-ui/unified-llm-gateway/actions/workflows/ci.yml)

A Java 17 portfolio prototype inspired by multi-provider gateways such as LiteLLM and Bifrost. One REST API, multiple model providers, and a lightweight browser playground. Independent AI-assisted demo; no employer code or data.

[Open the live playground on Render](https://unified-llm-gateway.onrender.com/)

## Quick start (no API keys or Maven required)

Requires a JDK 17 or later. From this repository root on macOS/Linux:

```bash
export GATEWAY_KEY="$(openssl rand -hex 24)"
export MOCK_MODE=true
sh run.sh
```

Open http://127.0.0.1:8080 and select **Use mock key** to load simulated OpenAI, Claude, and Gemini models. Submit the same prompt to the selected models, then pick a response. To simulate an unavailable provider, generate a mock key from the **Unified API** tab with `failing` as one of the model IDs. The original operator playground lives at `/gateway` and uses `GATEWAY_KEY`.

## Public comparison playground

Run the standalone playground locally to try live provider requests:

```bash
PLAYGROUND_ONLY=true MOCK_MODE=false sh run.sh
```

### Compare models with one key

1. Open **Unified API**, select OpenAI, Claude, or Gemini, and enter the corresponding provider keys in the masked fields. Edit the model IDs to match your provider accounts.
2. Select **Generate unified key**, then **Compare with this key**. If you already have a unified key, paste it into the masked field on **Compare Models** and select **Load models**.
3. Select the models you want to compare, enter a prompt, and select **Run comparison**. Each model receives the same prompt. The response cards show the reply and latency or an error. You can highlight your preferred response.

**Compare Models** sends only the unified bearer key to list and call the models it authorizes. Enter raw provider keys only when generating a unified key in the **Unified API** tab. The experimental playground keeps keys out of databases, logs, and browser storage. Provider calls use the visitor's account quota or billing.

Responses include provider-reported input, output, and total token usage when available. The gateway uses the [Models.dev](https://models.dev/) catalog for model limits, per-million-token prices, and estimated USD cost. Estimates exclude charges the catalog and usage response cannot account for. Missing pricing or usage leaves the estimate unavailable.

### Unified API for experiments

Open **Unified API**, select the providers and models you want, and enter their keys in the masked fields. Generate one unified key and use it as a bearer token with the base URL shown in the tab (`/api/unified/v1`). Use `GET /models` relative to that URL to list the models attached to the key. Send text chat requests to `POST /chat/completions` with a listed model such as `openai/gpt-4o-mini`.

Treat the unified key as a secret. It carries the selected provider keys encrypted and authenticated with an in-memory encryption key. The gateway does not maintain a credential database, and the playground uses no browser storage for keys. Unified keys expire after one hour or when the service restarts. Requests must reach the issuing instance, so this experimental mode is intended for a single instance and is unsuitable for unattended production use. Provider calls use the visitor's account quota or billing.

To create a public deployment, connect this repository in Render and create a Blueprint using [render.yaml](render.yaml). It defines a free Docker web service, checks `/health`, and enables live comparison in standalone mode. Render supplies `PORT` and the Dockerfile binds to all interfaces. The standalone service doesn't require server-side provider keys or a gateway bearer key, and the operator playground, metrics, and configured-provider API are disabled. The free service can take time to wake after a period of inactivity.

## API contract

| Method | Path | Authentication |
|---|---|---|
| GET | / | Browser playground, public |
| POST | /api/unified/keys | Provider keys in live playground mode |
| GET | /api/unified/v1/models | Unified bearer key |
| POST | /api/unified/v1/chat/completions | Unified bearer key |
| POST | /api/compare | Per-provider API key for direct clients |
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

## Operator live mode

Stop the mock server and set MOCK_MODE=false. Configure at least one provider using environment variables. Use an API model ID available to your provider account. Keep operator-managed provider keys in server environment variables and out of Git.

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
