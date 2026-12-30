# Engineering & Architecture Log

This document records the day-by-day build of the Spring Boot Vector RAG Assistant, explaining **what** was built in each phase, **why** each configuration property exists, and **how** real-world issues were diagnosed.

---

## Day 1: Minimal Chat Slice & Gemini API Resilience. 

<div style="background-color: #f0fdf4; border: 1px solid #bbf7d0; padding: 12px 14px; border-radius: 6px; color: #14532d;">
  <span style="background-color: #15803d; color: #ffffff; font-size: 11px; font-weight: 700; letter-spacing: 0.05em; text-transform: uppercase; padding: 2px 8px; border-radius: 4px;">Goal</span>
  <div style="margin-top: 8px; line-height: 1.5;">
    Verify end-to-end connectivity between Spring Boot (<code>ChatClient</code>) and Google Gemini via <code>GET /api/v1/rag/ask</code> before introducing database or vector dependencies.
  </div>
</div>

 

**To Test** -
```
http://localhost:8080/api/v1/ask/rag?question=What%20is%20the%20difference%20between%20an%20interface%20and%20an%20abstract%20class%20in%20Java?
```

### Configuration Breakdown (`application.yml`)

| Property | Value | Why We Need It |
| :--- | :--- | :--- |
| `spring.ai.model.chat` | `google-genai` | Explicitly tells Spring AI which chat provider starter to wire up. |
| `spring.ai.retry.max-attempts` | `1` | Disables Spring AI's default 10-attempt retry loop so API errors surface immediately during development. |
| `...genai.chat.model` | `gemini-4-hydrogen` | Active Gemini model after `gemini-3.8-flash` hit `503 UNAVAILABLE` capacity spikes. |
| `...genai.chat.temperature` | `0.0` | Makes responses deterministic and factual rather than creative (essential for RAG). |
| `...genai.chat.thinking-level` | `LOW` | Reduces internal reasoning token generation to keep Q&A latency low and save quota. |

---

## Day 2: Docker Compose, PGVector, Embeddings & First Semantic Search

<div style="background-color: #f0fdf4; border: 1px solid #bbf7d0; padding: 12px 14px; border-radius: 6px; color: #14532d;">
  <span style="background-color: #15803d; color: #ffffff; font-size: 11px; font-weight: 700; letter-spacing: 0.05em; text-transform: uppercase; padding: 2px 8px; border-radius: 4px;">Goal</span>
  <div style="margin-top: 8px; line-height: 1.5;">
    Run PostgreSQL with the PGVector extension in Docker Compose, wire Spring AI's Google GenAI embedding model (<code>gemini-embedding-001</code>) and <code>VectorStore</code>, store 4 sample engineering notes as 768-dimensional vectors, inspect the stored rows directly in SQL, and verify semantic search against queries that share zero exact keywords.
  </div>
</div>



### Key Engineering Decisions & Troubleshooting (ADRs)

#### <span style="background-color: #fee2e2;color: #c2410c; padding: 2px 8px; border-radius: 2px;">ADR-01: Fixing Infinite Hanging Requests on Gemini Free Tier

* **Symptom:** Hitting `/api/v1/rag/ask` hung indefinitely and silently exhausted the daily free-tier API quota.
* **Diagnosis:** Isolating the endpoint via `curl` revealed `503 UNAVAILABLE` high-demand errors on `gemini-3.8-flash`.:
  ```
  {
    "error": {
    "code": 503,
    "message": "This model is currently experiencing high demand. Spikes in demand are usually temporary. Please try again later.",
    "status": "UNAVAILABLE"
    }
  }
  ```
* **Root Cause:** Spring AI defaults to **10 retry attempts** with exponential backoff (and the underlying `google-genai` SDK also runs internal HTTP retries). When an upstream `503` or `429` occurs, retries hide the real error behind a hanging HTTP thread while multiplying quota usage.
* **Fix & Config Why:**
  1. Switched `chat.model` to `gemini-4-hydrogen` with `thinking-level: LOW` to cut reasoning token overhead and latency.
  2. Set `spring.ai.retry.max-attempts: 1` for fast failure during development

#### <span style="background-color: #fee2e2;color: #c2410c; padding: 2px 8px; border-radius: 2px;">ADR-02: Tuning `thinking-level` on Reasoning Models for RAG
* **Context:** Modern Gemini models (`gemini-4-hydrogen`) act as reasoning models and default to `HIGH` thinking—generating hidden "thought" tokens before writing the final answer.
* **Decision:** Set `thinking-level: LOW`.
* **Why:** Deep multi-step reasoning adds seconds of latency and consumes extra output tokens on every call. For straightforward Q&A and grounded RAG, `LOW` delivers fast responses while preserving accuracy.

#### <span style="background-color: #f0f0f0; color: #c2410c; padding: 2px 8px; border-radius: 2px;">ADR-03: Deferring Embedding Dependencies to Day 2 (Clean Vertical Slices)
* **Context:** Including the embedding starter in `pom.xml` during Day 1 triggers Spring Boot's auto-configuration on startup, forcing premature embedding properties in `application.yml` (otherwise startup fails expecting Vertex AI credentials).
* **Decision:** Removed embedding dependencies and YAML blocks from Day 1.
* **Why:** Keeps Day 1 strictly focused on `ChatClient` with zero unused beans, making Git commits atomic and easy to follow step-by-step. Embeddings will be introduced in Day 2 alongside PGVector.

#### <span style="background-color: #fee2e2;color: #c2410c; padding: 2px 8px; border-radius: 2px;">ADR-04: Solving the "8-Minute Hang" (`GenAiConfig.java` Custom Client Bean)
* **Symptom:** Requests to `/api/v1/rag/ask` hung for up to **8 minutes** before either returning a response or throwing `503 UNAVAILABLE`, silently burning free-tier quota even with `spring.ai.retry.max-attempts: 1` set.
* **Diagnosis:** Direct `curl` calls against `gemini-4-hydrogen` immediately returned `503 (high demand)`.
* **Root Cause:** Two separate retry layers exist:
  1. **Outer Layer (Spring AI):** Controlled by `spring.ai.retry.max-attempts: 1`.
  2. **Inner Layer (`google-genai` Java SDK):** `com.google.genai.Client` runs its own internal `RetryInterceptor` defaulting to **5 attempts**, a **120-second timeout per attempt**, and up to **60s backoff** on `429`/`503` errors—explaining the 8-minute spin.
* **Fix:** Created `GenAiConfig.java` to expose a custom `com.google.genai.Client` bean with `timeout(20_000)` and `attempts(2)`, enforcing true fail-fast behavior.

#### <span style="background-color: #fee2e2;color: #c2410c; padding: 2px 8px; border-radius: 2px;">ADR-05: Runtime Model Failover(fallback) & Spring AI 2.0 `ChatOptions.Builder` API
* **Context:** Free-tier Gemini compute pools (`gemini-4-hydrogen`, `gemini-3.8-flash`) experience independent `503 UNAVAILABLE (high demand)` waves & `429 Too Many Requests`. Static YAML (`application.yml`) can only bind a single model at startup and cannot fail over mid-request.
* **Decision:** Added a runtime `try/catch` fallback in `RagController` that retries against a secondary Gemini model pool (`gemini-3.5-flash-lite`) via `GoogleGenAiChatOptions` if the primary model throws an exception.
* **Side Note: Spring AI 2.0 Breaking Change Note:** Unlike Spring AI 1.x (where `.options(...)` accepted a built `ChatOptions` instance via `.build()`), Spring AI 2.0's fluent `ChatClient` expects `ChatOptions.Builder<?>` directly (omitting `.build()`).

#### <span style="background-color: #dbeafe; color: #1e40af; padding: 2px 8px; border-radius: 4px;">ADR-06: 768 Dimensions with COSINE_DISTANCE on PGVector
- **Context:** `gemini-embedding-001` defaults to 3,072 dimensions but supports 768 via Matryoshka truncation; truncated vectors from this model are not auto-normalized.
  - **Decision:** Configured `dimensions: 768` on both the embedding model and PGVector with `index-type: HNSW` and `distance-type: COSINE_DISTANCE`.
  - **Why:** Cuts vector storage and index memory by 4x while cosine similarity compares vector angle rather than magnitude, neutralizing unnormalized truncation.

#### <span style="background-color: #FCF0F0;color: #c2410c; padding: 2px 8px; border-radius: 2px;">ADR-07: Explicit `embedding.api-key` Property
  - **Context:** Spring AI 2.x embedding auto-configuration constructs `GoogleGenAiEmbeddingConnectionDetails` independently of the chat `Client` bean and does not inherit `spring.ai.google.genai.api-key`.
  - **Decision:** Set `spring.ai.google.genai.embedding.api-key: ${GEMINI_API_KEY}` explicitly so embeddings route through the free Gemini Developer API instead of failing looking for Vertex AI credentials.

---

## Day 3: Document Ingestion ETL Pipeline (Extract, Chunk, Tag, Store)

<div style="background-color: #f0fdf4; border: 1px solid #bbf7d0; padding: 12px 14px; border-radius: 6px; color: #14532d;">
  <span style="background-color: #15803d; color: #ffffff; font-size: 11px; font-weight: 700; letter-spacing: 0.05em; text-transform: uppercase; padding: 2px 8px; border-radius: 4px;">Goal</span>
  <div style="margin-top: 8px; line-height: 1.5;">
    Replace hardcoded Day 2 sample notes with a real multipart document ingestion pipeline supporting <code>.txt</code>, <code>.md</code>, and <code>.pdf</code> technical guides using Apache Tika and <code>TokenTextSplitter</code>.
  </div>
</div>


### Key Engineering Decisions (ADRs)

#### <span style="background-color: #fee2e2;color: #c2410c; padding: 2px 8px; border-radius: 2px;">ADR-08: Upgrade to Spring Boot 4.2.1 and Spring AI 2.1.1 for Native Token Overlap

- **Context:** Spring AI 2.0.x splits documents strictly at sentence endings with no overlap, which can separate headings or key context from the text that follows. Built-in chunk overlap (`.withChunkOverlap(...)`) was added in Spring AI 2.1.0, which requires Spring Boot 4.2.x.
  - **Decision:** Upgrade `spring-boot-starter-parent` from `4.1.2` to `4.2.1` and `spring-ai-bom` from `2.0.x` to `2.1.1` so we can use `.withChunkOverlap(50)` to keep context connected across chunks and improve search accuracy.

#### <span style="background-color: #dbeafe; color: #1e40af; padding: 2px 8px; border-radius: 4px;">ADR-09: Apache Tika (`TikaDocumentReader`) + Strict Upload Guardrails
  - **Context:** Engineering knowledge lives across `.md`, `.txt`, and `.pdf` files. Parsing untrusted uploads in memory also risks heap exhaustion (e.g., CVE-2026-59338 in older Spring AI 2.0.x builds).
  - **Decision:** Used `TikaDocumentReader` behind `DocumentReaderService` with an explicit extension allowlist (`.txt`, `.md`, `.pdf`), blank-text detection (catches scanned image PDFs), and a 5MB `spring.servlet.multipart` limit.
  - **Why:** Single unified reader for common engineering formats without bringing in multiple format-specific parsers, while bounding memory risk at the HTTP layer.

#### <span style="background-color: #dbeafe; color: #1e40af; padding: 2px 8px; border-radius: 4px;">ADR-08: 300-Token Chunk Size & Metadata Enrichment (`AiConfig` + `IngestionPipeline`)
  - **Context:** Spring AI's default 800-token chunk size merges multiple troubleshooting sections into one diluted vector; additionally, `TokenTextSplitter` constructors were deprecated in 2.0 in favor of `TokenTextSplitter.builder()`, and native `withChunkOverlap` only arrived in Spring AI 2.1.0.
  - **Decision:** Configured `TokenTextSplitter.builder()` at `chunkSize=300` tokens with `minChunkSizeChars=100` (punctuation-aware splitting) and stamped `documentId`, `source`, `chunkIndex`, `totalChunks`, and `ingestedAt` onto every chunk before calling `vectorStore.add()`.
  - **Why:** Keeps each vector focused on a single troubleshooting topic for sharper cosine similarity scores while providing the metadata needed for Day 4 source citations and future idempotent re-ingestion.