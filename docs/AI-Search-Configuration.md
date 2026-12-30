# AI Search Configuration

Fable's AI Semantic Search can be customized from **Settings → AI Search** in the web UI.

When you save AI Search settings in the UI, Fable pushes the active configuration to the `fable-ai-search` sidecar (`/v1/config`), which persists it to `/models/config.json`. Container environment variables on `fable-ai-search` (such as `LLM_MODEL`, `HF_HOME`, and `AI_SEARCH_SHARED_SECRET`) only control startup defaults and container wiring.

## Model Selection

> **WARNING**: If you change your embedding model in **Settings → AI Search**, any previously generated book embeddings will become mathematically incompatible with the new model and search will fail. Fable will display an orange warning badge on books with mismatched embeddings. You will need to re-click **Embed for AI Search** to regenerate them for the new model.

Default models (lightweight and CPU-friendly):
- **Embedding Model:** `BAAI/bge-small-en-v1.5` (384 dimensions)
- **Local LLM Model:** `qwen2.5:1.5b` (startup container default via `LLM_MODEL` env var; runtime selection managed in Settings → AI Search)

## External AI Providers (Ollama, OpenAI, etc.)

Instead of downloading and running models locally inside the container, you can configure **Settings → AI Search** (and LLM Profiles) to point to an external OpenAI-compatible API or remote Ollama server.

## Search & Performance Tuning

Tune retrieval and synthesis settings in **Settings → AI Search** (persisted in Fable's DB and synced to `/models/config.json` on the sidecar):

- **Top K** (default: `5`)
- **Similarity Threshold** (default: `0.3`)
- **Max Tokens** (default: `768`)
- **Temperature** (default: `0.1` for factual synthesis)

## Retrieval performance (no re-embed)

AI Search stores a binary `embedding_blob` alongside the existing JSON `embedding_vector`.
Search scores vectors with a vectorized (numpy) pass over the whole corpus/scope, then loads
passage text only for the top candidates. Existing embeddings are backfilled to blob form
lazily on search — **you do not need to re-embed** your library for this optimization.

> Native MariaDB `VECTOR` indexes require MariaDB 11.7+ (Community). Fable’s documented
> MariaDB 11.4 image stays compatible via the blob + numpy path.

## Optional Shared Secret (Java ↔ AI Search sidecar)

By default the AI Search container trusts the Docker network (optional install). To lock down `/v1/*` endpoints, set the **same** value on both the Fable API and the AI Search service:

```ini
AI_SEARCH_SHARED_SECRET=change-me-to-a-long-random-string
```

- Java sends header `X-Fable-Ai-Search-Secret` on all AI Search HTTP calls when the value is non-blank.
- Python rejects `/v1/*` requests with `401` when the secret is set and the header is missing/wrong.
- `/health` stays open for container probes and the Settings status panel.
- Leave blank (default) for home installs that do not need the extra lock.
