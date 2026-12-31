# Notes

## The Big Picture (What We Are Building & Why)

Imagine your company hires a brilliant consultant (Google Gemini). They know general Java, databases, and computer science, **but they have never seen your company's internal documents, error codes, or troubleshooting guides.** If an engineer asks them *"Why is our Pune payments service throwing Error 504?"*, they will either guess blindly or give generic internet advice.

We are building an **Engineering Knowledge Assistant**: an internal backend service where engineers upload their team's troubleshooting guides, and anyone can ask questions and get accurate answers **backed by those exact documents.**

## Some concepts -
### **1. What is RAG?**
<br>**RAG = Retrieval-Augmented Generation.** 
<br>In very simple language, it means giving an AI an open-book test instead of making it memorize everything.
- **Without RAG (Closed-book exam):** You ask Gemini a question about your company's app. It has to guess from memory and makes things up.
- **With RAG (Open-book exam):**
  - **Retrieval (Search):** Your Spring Boot app searches your Postgres database and pulls out the 2-3 most relevant paragraphs from your company's manuals.
  - **Augmented (Attach):** Your app pastes those 2-3 paragraphs right into the prompt alongside the user's question. 
  - **Generation (Answer):** Gemini reads only those attached paragraphs and writes a clear answer in plain English.
That's the entire mystery of RAG. It is just Database Search + Copy-Paste into Prompt + Ask AI.


---

# Day 1: Basic Gemini LLM Integration & Spring AI Setup
**In short on what we did on day 1:**

> What Day 1 was for (The Talking Brain): We connected your Spring Boot app to the brilliant consultant (Gemini Chat). We asked a general question over HTTP, and Gemini answered. Zero database, zero company documents. We just proved *"my Java app can reliably talk to an AI over the internet."*

## 1. Objective
   Bootstrap a Java 25 Spring Boot application, integrate the Spring AI Google GenAI dependency, configure your Gemini API key securely, and expose a basic REST endpoint to chat with the model.

## 2. Why this feature exists
   This establishes the foundational HTTP communication between your backend and the LLM. You must verify that your Spring Boot application can successfully authenticate and exchange tokens with Gemini before adding the complexity of databases and documents.

## 3. Essential Concepts

- **API Key Management:** API keys should never be committed to Git. They are injected at runtime via environment variables. 
- **Spring AI ChatClient:** A fluent builder interface that abstracts away the specific provider (Gemini). If you switch to OpenAI later, your Java code remains identical; only the dependency and YAML config change. 
- **Model Selection:** `gemini-4-hydrogen` (fallback to `gemini-3.5-flash-lite`, which is optimized for fast, low-latency text responses on the free tier.)

---

# Day 2: Docker Compose, PGVector, Embeddings & First Semantic Search
**In short on what we did on day 2:**
> What Day 2 was for (The Smart Filing Cabinet): We set up a local PostgreSQL database that understands meaning, not just exact word matches. We saved 4 tiny sample troubleshooting notes inside it and proved that searching *"running out of database connections"* finds the *"HikariCP pool exhaustion"* note, even though zero words matched.
## 1. Objective
   Run PostgreSQL with the PGVector extension in Docker Compose, wire Spring AI's Google GenAI embedding model (`gemini-embedding-001`) and `VectorStore`, store 4 sample engineering notes as 768-dimensional vectors, inspect the stored rows directly in SQL, and verify semantic search against queries that share zero exact keywords.
## 2. Why This Feature Exists
Relational databases (`LIKE`, B-tree indexes) and traditional full-text search match words, not meaning. An engineer searching for `"database connections running out"` will miss a runbook titled `"HikariCP pool exhaustion"` if you rely on keyword matching alone. Embeddings convert text into numeric coordinates representing meaning, and PGVector lets PostgreSQL index and search those coordinates inside the same relational engine you already know.
## 3. Essential Concepts
### A. Embeddings & Semantic Search
- **What an embedding represents:** A fixed-length array of floating-point numbers (a vector) encoding the semantic meaning of a piece of text. 
- **How text becomes a vector:** Your app sends text to an embedding model (`gemini-embedding-001`), which returns a numeric vector rather than a chat reply. 
- **Why similar meaning lands nearby:** Embedding models are trained on massive text corpora so passages used in similar contexts produce vectors pointing in similar directions. 
- **Keyword search vs. semantic search:**

| Dimension | Keyword Search (`ILIKE` / Full-Text) | Semantic Search (Embeddings + PGVector) |
| :--- | :--- | :--- |
| **Matches on** | Exact words or word stems | Conceptual meaning |
| **Finds synonyms?** | No (`"pool exhausted"` misses `"out of connections"`) | Yes |
| **Finds exact error codes?** | Excellent (`ERR_CONN_5041`) | Weak (arbitrary codes carry little linguistic meaning) |
| **Compute cost** | Very low (local DB only) | Higher (embedding API call + vector distance scan) |

- **Dimensions & compatibility:** `gemini-embedding-001` defaults to 3,072 dimensions and supports truncating to 768 or 1,536 via Matryoshka Representation Learning. Hard rule: The model, dimension count, and PGVector column size (`vector(768)`) must match across ingestion and querying. If you later switch embedding models or change dimensions, every stored vector becomes incompatible and must be re-embedded from scratch.   
- **Similarity metrics (Cosine Distance):** Cosine measures the angle between two vectors, ignoring vector length/magnitude. Because truncated vectors from `gemini-embedding-001` (e.g., 768 instead of 3,072) are not auto-normalized by Google, COSINE_DISTANCE is the safe metric to use.
- **How similarity search works:** Your query text is embedded with the same model → PGVector uses an HNSW index (an approximate nearest-neighbor graph) to locate the closest stored vectors → Spring AI returns the `topK` closest `Document` objects along with a similarity score (`0.0` to `1.0`, higher means closer).

### What is PGVector ? 
pgvector is an extension inside Postgres that gives you a new column type (vector) to store list-of-number data alongside your normal text and IDs. (It lives inside PostgreSQL)

### Some Additional Fundamentals:
#### 1. PostgreSQL does NOT convert the runbook into a vector
- Postgres only stores and searches the numbers. 
- Your application (e.g., via Spring AI) sends the runbook text to an embedding model (like Gemini or OpenAI). That model turns the text into a list of numbers, and your app saves those numbers into Postgres.

#### 2. Similarity scores and distances are NOT stored in the database
- A score or distance only exists between two vectors (your search query vs. a stored runbook).
- Because the search query changes every time a user asks a question, Postgres calculates the cosine distance on the fly during your search query — it doesn't save a static score when you insert the runbook.

#### 3. Runbooks are usually split into chunks first
- Instead of turning a massive 10-page runbook into one single vector, you usually break it into smaller sections or paragraphs ("chunks"). Each chunk gets its own row and its own 768-dimension vector so search results point to the exact troubleshooting step needed.

### How the flow actually works

| Step |	What Happens |	Who Does It?
|------|-------------|-------|
|1. **Save**	|Runbook text is converted into 768 numbers.	|**Embedding Model** (via your app)|
|2. **Store**	|Original text + 768 numbers are saved as a row. (No score yet)	|**PostgreSQL** (`pgvector`)|
|3. **Query**	|User's question ("DB pool exhausted") is turned into 768 numbers.	|**Embedding Model** (via your app)|
|4. **Match**	|Postgres compares the query numbers to all saved rows and calculates cosine distance on the fly to rank the best matches.	|**PostgreSQL** (`pgvector`)|


### B. Docker Fundamentals
- **Image:** Read-only blueprint (`pgvector/pgvector:pg16`). 
- **Container:** Running instance created from an image (`eka_pgvector`). 
- **Port mapping (`5432:5432`):** `<host-port>:<container-port>` exposes the container's Postgres port to your local JVM. 
- **Volume (`eka_pgdata:/var/lib/postgresql/data`):** Persistent storage managed by Docker so database rows survive container restarts (`docker compose down`). Passing -v deletes the volume.
- **Environment variables:** Pass initial DB credentials (`POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`) without baking them into the image. 
- **Docker Compose:** Declarative YAML file to start and stop all local infrastructure with one command.

## 4. Architecture & Data Flow
```
WRITE PATH (Seed Sample Docs):
POST /api/v1/ingest/sample
  --> VectorStore.add(List<Document>)
    --> Google GenAI Embedding API (gemini-embedding-001, 768 dims)
      --> INSERT INTO vector_store (id, content, metadata, embedding)

READ PATH (Semantic Search):
GET /api/v1/ingest/search?query=database+connections+running+out&topK=2
  --> VectorStore.similaritySearch(SearchRequest)
    --> Google GenAI Embedding API (query text -> 768-dim query vector)
      --> PGVector HNSW Cosine Similarity Query
        --> Top-K Documents (text + metadata + similarity score)
```

## 5. Prerequisites
- Day 1 compiles and returns answers from `GET /api/v1/rag/ask`. 
- Docker Desktop is open and running. 
- `GEMINI_API_KEY` is configured in your shell or IntelliJ Run Configuration. 
- Port `5432` is free on your machine (or note the `5433` adjustment in Section 10 below).

## 6. Dependencies and Configuration
- pom.xml — `spring-ai-starter-model-google-genai-embedding`, `spring-ai-starter-vector-store-pgvector`, `postgresql`
- docker-compose.yml
- application.yml — `spring.datasource`, `embedding`, `vectorstore.pgvector`
- **Why `embedding.api-key` is still needed even with `GenAiConfig`:** 
`GoogleGenAiTextEmbeddingAutoConfiguration` builds its own `GoogleGenAiEmbeddingConnectionDetails` bean from `spring.ai.google.genai.embedding.api-key` rather than reusing your chat `Client` bean.
## 7. Implementation Instrutions
IngestionController
- We put Day 2's seed and search verification endpoints directly in ingestion/ so there are no throwaway packages

**Key things to notice:**
- `VectorStore` is an interface—your controller never imports `PgVectorStore` or `GoogleGenAiTextEmbeddingModel` directly.
- `new Document(text, metadata)` pairs raw text with structured JSON metadata (`source`, `topic`) that we will later return as citations.
- `SearchRequest.builder().query(query).topK(topK).build()` triggers embedding generation for query and runs the PGVector cosine lookup automatically.
- `doc.getScore()` exposes the similarity score so you can observe how close (or weak) each match actually is.   

## 8. How to Run It
### 1. **Start Docker Desktop**

<a id="start-docker-postgres"></a>
### 2. **Start Postgres + PGVector** 
   (In the project directory where docker-compose.yaml is located):
   ```bash
   docker compose up -d
   ```
![day_2_Postgres_and_pgvector_started_as_seen_in_docker_desktop.png](assets/day2/day_2_Postgres_and_pgvector_started_as_seen_in_docker_desktop.png)

### 3. **Confirm the container is healthy:**
   ```bash
   docker ps
   ```
   Wait until `STATUS` shows `(healthy)`.
   ![Started Docker Postgres + PGVector.png](assets/day2/starting_postgres_and_pgvector_docker.png)


### 4. **Start Spring Boot** 
   ...from IntelliJ or terminal (`./mvnw spring-boot:run`).
   ![started_spring_boot_monitoring_hikaripool_logs.png](assets/day2/started_spring_boot_monitoring_hikaripool_logs.png)

## 9. How to Verify It Works (Run All 4 Checks)
### <span style="color: #0066cc;">Check 1 — Seed the 4 sample notes:
```bash
curl -X POST http://localhost:8080/api/v1/ingest/sample
```
**Expected:** `{"status":"ingested","count":4}`. 
*(Run this once—calling it twice inserts duplicate rows, which is a great hint for why Day 3/idempotency matters.)*
![day_2_ingest_sample_notes.png](assets/day2/day_2_ingest_sample_notes.png)

### <span style="color: #0066cc;">Check 2 — Inspect the actual vector rows inside Docker Postgres:
```bash
docker exec -it eka_pgvector psql -U eka_user -d eka_db -c "SELECT id, left(content, 55) AS preview, metadata, vector_dims(embedding) AS dims FROM vector_store;"
```
You should see 4 rows, your JSON metadata, and dims = 768. You just traced text all the way into a 768-float vector stored in PostgreSQL.
![day_2_inspecting_actual_vector_rows_inside_docker_postgres.png](assets/day2/day_2_inspecting_actual_vector_rows_inside_docker_postgres.png)

###  <span style="color: #0066cc;">Check 3 — Semantic match with ZERO shared keywords:
```bash
curl -G --data-urlencode "query=app is running out of database connections" "http://localhost:8080/api/v1/ingest/search?topK=2"
```
**Expected:** 
The db-runbook.md (HikariCP) note ranks #1 with the highest score, even though "HikariCP" and "exhaustion" are not in your query.
![day_2_semantic_match_with_zero_shared_keywords.png](assets/day2/day_2_semantic_match_with_zero_shared_keywords.png)

### <span style="color: #0066cc;">Check 4 — Deliberate failure test (observe similarity search's limitation):
```bash
curl -G --data-urlencode "query=how to bake sourdough bread" "http://localhost:8080/api/v1/ingest/search?topK=2"
```
Notice that PGVector still returns 2 engineering notes, just with a lower score! Record the scores from Check 3 vs. Check 4—this proves why topK alone causes hallucinations if you don't enforce a similarityThreshold and grounding rules (Day 5).
![day_2_observing_similarity_searchs_limitation_by_deliberate_failure.png](assets/day2/day_2_observing_similarity_searchs_limitation_by_deliberate_failure.png)

### Dev Testing Observations
Our Day 2 numbers worked exactly as intended. Look at the gap between your two tests:
- **Relevant query** (``"app is running out of database connections"``): Matched `db-runbook.md` (HikariCP) at score `0.71` (`distance: 0.29`). 
- **Irrelevant query** (``"how to bake sourdough bread"``): Best match in the database was Redis at score `0.44` (`distance: 0.56`).

Notice the simple math Postgres just did: `score = 1 - distance` (`1 - 0.29 = 0.71`). Closer to `1.0` means closer in meaning. That gap between `0.71` and `0.44` is how we will later stop the AI from answering nonsense questions.

## 10. Common Errors and Debugging Steps
- **Port `5432` already in use:** Stop your local Postgres service, or map `"5433:5432"` in `docker-compose.yml` and change `spring.datasource.url` to `jdbc:postgresql://localhost:5433/eka_db`. 
- **Startup fails asking for Vertex AI project ID / location:** Confirm `spring.ai.google.genai.embedding.api-key: ${GEMINI_API_KEY}` is indented directly under `embedding:` (not under `text:`). 
- `ERROR: expected 1536 dimensions, not 768` (or vice versa): Both `spring.ai.google.genai.embedding.text.dimensions` and `spring.ai.vectorstore.pgvector.dimensions` must be `768`. If a mismatched table was already created, wipe the Docker volume cleanly with `docker compose down -v && docker compose up -d` and restart the app. 
- `400` / batch error on `vectorStore.add(docs)`: If Gemini's free-tier endpoint rejects a multi-item batch, temporarily loop `docs.forEach(doc -> vectorStore.add(List.of(doc)));` and tell me the exact stack trace so we document it in your ADR log. 
- Duplicate rows after calling `/sample` multiple times: Clear the table anytime with:
```bash
docker exec -it eka_pgvector psql -U eka_user -d eka_db -c "TRUNCATE TABLE vector_store;"
```

---

# Day 3: Document Ingestion, Text Extraction & Chunking

## 1. Objective
Replace Day 2's hardcoded `/sample` notes with a real file ingestion pipeline (`POST /api/v1/ingest/upload`) that accepts `.txt`, `.md`, or `.pdf` technical guides, **extracts** text with Apache Tika, **chunks** it with `TokenTextSplitter`, stamps rich source metadata onto every chunk, and **stores** the resulting 768-dimensional vectors in PGVector.

## 2. Why This Feature Exists
An Engineering Knowledge Assistant is useless if developers have to edit Java code to add documentation. Separating ingestion into three clean classes (`IngestionController` → `DocumentReaderService` → `IngestionPipeline`) gives you a testable, reusable ETL workflow—and lays the exact foundation needed later for Day 6 unit tests and optional async RabbitMQ ingestion.

## 3. Essential Concepts (Depth Classification)
- **ETL Pipeline** (`DocumentReader` → `DocumentTransformer` → `DocumentWriter`) — Spring AI's clean separation of extracting text, transforming/splitting it, and writing to a vector store.
- Apache Tika (`TikaDocumentReader`): Universal document parser that extracts plain text from PDF, DOCX, Markdown, HTML, and TXT using one Java class.
- `TokenTextSplitter`:
  - `TokenTextSplitter` is a **DocumentTransformer** class in **Spring AI** (`org.springframework.ai.transformer.splitter.TokenTextSplitter`) used to split large documents into smaller text chunks based on **token count** rather than character count.
  - It is primarily used in Retrieval-Augmented Generation (RAG) ETL pipelines to ensure text chunks fit within an embedding model's or LLM's strict token limits before generating vector embeddings.
  - Key Config Params:
    - <small>`chunkSize` *(Default: 800)*. The target maximum number of tokens per chunk.</small>
    - <small>`minChunkSizeChars` *(Default: 350)*. The minimum character length required before looking for a punctuation split point.</small>
    - <small>`minChunkLengthToEmbed` *(Default: 5)*. Discards leftover trailing chunks shorter than this character length.</small>
    - <small>`chunkOverlap` **(Spring AI 2.1+)**. Defines how many tokens overlap between consecutive chunks to preserve context across boundaries.</small>

    > [!IMPORTANT]
    > Built-in `.withChunkOverlap(...)` was added in **Spring AI 2.1.0**. In **Spring AI 2.0.x (2.0.0–2.0.3)**, `TokenTextSplitter` splits cleanly at token limits and sentence punctuation marks (`.`, `?`, `!`, `\n`) without native token overlap.

- **Chunk Metadata Enrichment**:
  Tagging every chunk with `documentId`, `source` (filename), `chunkIndex`, and `totalChunks` so Day 4 can cite exact sources and later support deleting/re-uploading a specific file.
- **Ingestion Failure Modes**:
  - **Scanned PDFs:** <small>A PDF made of scanned images has no selectable text; Tika returns an empty string (needs OCR—out of scope for MVP). </small> 
  - **Duplicate uploads:** <small>Uploading the same file twice inserts duplicate chunks into `vector_store`, skewing `topK` results so all top 3 results might be copies of the exact same paragraph! (In production, we solve this via SHA-256 content hashing or deleting prior chunks by `source`/`documentId` before re-inserting.)   </small>
  -  <a id="tika-security-fix"></a>**Memory exhaustion on untrusted uploads:** 
  <small> `TikaDocumentReader` parses files in memory (Spring AI 2.0.3 / 2.1.0 patched `CVE-2026-59338` regarding unbounded Tika write limits). Always cap upload sizes at the HTTP layer (`spring.servlet.multipart.max-file-size`) and allowlist extensions.</small>
    - ***To Explain above:***
        >
        >**1. "Memory exhaustion on untrusted uploads"**
        >
        >**What it means:** If you allow random users ("untrusted uploads") to upload files, a malicious or careless user could upload a massive file — or a tiny compressed file (like a "zip bomb" or deeply nested PDF) that expands into gigabytes of text when opened.
        > 
        >• **The result:** Your server tries to load all that text into its RAM at once, runs out of memory, and crashes (`OutOfMemoryError`).
        > 
        > ---
        >**2. "`TikaDocumentReader` parses files in memory..."**
        >
        >**What it means:** `TikaDocumentReader` (the Spring AI tool that reads text out of PDFs, Word docs, etc.) loads the extracted text directly into your server's RAM.
        > 
        >**The bug (CVE-2026-59338):** Older versions of Spring AI did not put a safety cap on how much text Apache Tika was allowed to extract into memory at once. Updating to Spring AI 2.0.3 or 2.1.0 adds a built-in safety limit to stop Tika before it eats all your RAM.
        >
        > ---
        >**3. "Always cap upload sizes at the HTTP layer..."**
        >
        >**What it means:** Don't wait until `TikaDocumentReader` opens the file to realize it's too big. Reject oversized files at the front door (when the HTTP request first arrives).
        >
        >**How to do it:** Add this to your `application.yml` (or `application.properties`) so Spring Boot blocks anything larger than, say, 10MB before your code even touches it:
        > ```YML
        > spring:
        >   servlet:
        >       multipart:
        >           max-file-size: 10MB
        >           Max-request-size: 10MB
        > ```
        >         
        > ---
        > **4. "...and allowlist extensions"**
        > 
        >**What it means:** Only accept the exact file types your app actually expects (like `.pdf`, `.txt`, `.docx`) and block everything else. Tika supports hundreds of obscure formats, some of which are much easier to exploit than plain text or standard PDFs.
        > 
        > 

## 4. Architecture & Data Flow
```
POST /api/v1/ingest/upload (multipart/form-data: file=runbook.md)
  │
  ▼
IngestionController
  │  (HTTP boundary: receives MultipartFile, returns IngestResponse JSON)
  ▼
DocumentReaderService
  │  (1. Validates non-empty file & allowed extension: .txt, .md, .pdf)
  │  (2. TikaDocumentReader extracts raw text -> List<Document>)
  │  (3. Rejects blank text, e.g., scanned image-only PDFs)
  ▼
IngestionPipeline
  │  (1. TokenTextSplitter splits raw Document(s) into ~300-token chunks)
  │  (2. Stamps metadata: documentId, source, chunkIndex, totalChunks)
  │  (3. Calls VectorStore.add(chunks) -> Gemini Embedding API -> PGVector INSERT)
  ▼
HTTP 200 JSON: { documentId, filename, chunksStored }
```
![architecture & data flow of RAG.jpg](assets/day3/architecture%20%26%20data%20flow%20of%20RAG.jpg)

![RAG architecture & data flow in Spring AI.jpg](assets/day3/RAG%20architecture%20%26%20data%20flow%20in%20Spring%20AI.jpg)
*RAG architecture and data flow in Spring AI (Source: [Spring AI Reference: Retrieval Augmented](https://docs.spring.io/spring-ai/reference/concepts.html#concept-rag))*

## 5. Prerequisites
- Day 2 committed and working (`docker compose up -d` running `eka_pgvector`, `vector_store` table verified). 
- `GenAiConfig.java` is in `com.nitish.eka.config`. 
- Check what version of Spring AI your `pom.xml` uses (in `<spring-ai.version>`). If it is `2.0.0`–`2.0.2`, consider bumping to `2.0.3` (or `2.1.0`) when convenient for the [Tika security fix](#tika-security-fix)

## 6. How to Run it
1. Make sure [Docker Postgres is running](#start-docker-postgres) (`docker compose up -d`).
2. Clear Day 2's dummy rows *(if they exist)* so your database only holds clean Day 3 chunks:
   ```bash
   docker exec -it eka_pgvector psql -U eka_user -d eka_db -c "TRUNCATE TABLE vector_store;"
   ```
    - In below screenshot, viewing the sample records (that we added on Day 2) using Dbeaver:
   ![DBeaver viewing Sample data from PostGres.png](assets/day3/DBeaver%20viewing%20Sample%20data%20from%20PostGres.png)
    - ![PostGres Sample Ingestion records deleted using docker postgres truncate command.png](assets/day3/PostGres%20Sample%20Ingestion%20records%20deleted%20using%20docker%20postgres%20truncate%20command.png)
3. Start Spring Boot (`./mvnw spring-boot:run` or run from IntelliJ).

## How to Verify It Works (Run all 4 checks)

### <span style="color: #0066cc;">Check 1 – Upload the real runbook file:</span>
```bash
curl -X POST http://localhost:8080/api/v1/ingest/upload -F "file=@docs/samples/payment-service-runbook.md"
```
Expected JSON (exact `chunksStored` will be around 3–5 depending on token boundaries):
```json
{
  "documentId": "a1b2c3d4-...",
  "filename": "payment-service-runbook.md",
  "chunksStored": 4
}
```
Executed cURL from postman:
![day-3-upload-real-runbook-file-verified-via-postman.png](assets/day3/day-3-upload-real-runbook-file-verified-via-postman.png)
Notice that response says **4 chunks created**. So we should see 4 corresponding records in PostGres.

*Verified above on DBeaver:*
![day3-ingested-real-runbook-in-postgres-and-verified-records-chunks-on-dbeaver.png](assets/day3/day3-ingested-real-runbook-in-postgres-and-verified-records-chunks-on-dbeaver.png)

### <span style="color: #0066cc;">Check 2 – Inspect the chunked rows & metadata in Postgres:</span>
```bash
docker exec -it eka_pgvector psql -U eka_user -d eka_db -c "SELECT metadata->>'source' AS src, metadata->>'chunkIndex' AS idx, metadata->>'totalChunks' AS total, length(content) AS chars, left(content, 60) AS preview FROM vector_store ORDER BY (metadata->>'chunkIndex')::int;"
```

OR

postgres query:
```sql
SELECT 
    metadata->>'source' AS src, 
    (metadata->>'chunkIndex')::int AS idx, 
    (metadata->>'totalChunks')::int AS total, 
    length(content) AS chars, 
    left(content, 60) AS preview 
FROM vector_store 
ORDER BY src, idx;
```
Look at `idx`, `total`, `chars`, and `preview`. You should see your single Markdown file cleanly split into numbered chunks with `chunkIndex 0, 1, 2, ...` and full traceability metadata!
![day3-check2-inspecting-chunked-rows-and-metadata-in-postgres.png](assets/day3/day3-check2-inspecting-chunked-rows-and-metadata-in-postgres.png)

### <span style="color: #0066cc;">Check 3 – Search for a specific incident (verify the exact right chunk ranks #1):</span>
```bash
curl -G --data-urlencode "query=Why are checkout threads timing out waiting for JDBC connections during evening UPI traffic?" "http://localhost:8080/api/v1/ingest/search?topK=2"
```
**Expected:** <br>The `PAY-504` / `@Transactional` + HikariCP chunk ranks #1 with a strong score, while the Redis/JWT/RabbitMQ chunks rank lower.
![day3-check3-ingestion-search-api-searching-for-specific-incident-and-verifying-score.png](assets/day3/day3-check3-ingestion-search-api-searching-for-specific-incident-and-verifying-score.png)

### <span style="color: #0077cc;">Check 1, 2 & 3 i.e. Ingesting & Inspecting <span style="background-color:#e9ff32;">With Chunk Overlapping:</span></span>
![day3-check1-check2-check3-ingesting-runbook-with-CHUNK_OVERLAPPING.png](assets/day3/day3-check1-check2-check3-ingesting-runbook-with-CHUNK_OVERLAPPING.png)

### <span style="color: #0066cc;">Check 4 – Negative validation test (test your guardrails):</span>
#### <span style="background-color: #FFF5D9">A. Try uploading an unsupported file (e.g., `pom.xml`):
```bash
curl -i -X POST http://localhost:8080/api/v1/ingest/upload -F "file=@pom.xml"
```
**Expected:** <br>Request is rejected with `Unsupported file type. Allowed formats: [.txt, .md, .pdf]` (returns HTTP 500 for now; on Day 7 we will map `IllegalArgumentException` to a clean HTTP `400 Bad Request via GlobalExceptionHandler`).
![day3-check4-trying-to-ingest-unsupported-file.png](assets/day3/day3-check4-trying-to-ingest-unsupported-file.png)

#### <span style="background-color: #FFF5D9">B. Trying to Injest (a) File exceeding allowed size limit & (b) Scanned PDF:</span>
![day3-check4-trying-to-ingest-file-exceeding-allowed-limit-andscanned-pdf.png](assets/day3/day3-check4-trying-to-ingest-file-exceeding-allowed-limit-andscanned-pdf.png)

## Troubleshooting & Common Issues

- **Compile error on `TokenTextSplitter.builder()` or `withChunkOverlap`**
  Make sure `.withChunkOverlap(50)` is not uncommented if `pom.xml` targets Spring AI `2.0.x`. Chunk overlap support was introduced in Spring AI `2.1.0+`.
- **`MaxUploadSizeExceededException`**
  The uploaded file exceeds the `5MB` multipart limit configured in `application.yml`.
- **Scanned PDF returns `"No extractable text found"`**
  Expected behavior. Apache Tika extracts embedded text streams, not pixels from scanned images. Scanned PDFs require an OCR step prior to ingestion.
- **Gemini `429` rate limit during `vectorStore.add(chunks)`**
  Free-tier embedding APIs enforce per-minute request and token limits. Keep local test files small (1–10 pages). In production, large documents should be processed in batches using an async worker (e.g., RabbitMQ).
- **Duplicate rows when uploading the same file twice**
  *Known MVP limitation:* Re-uploading the same file currently appends duplicate chunks to `vector_store`. Future work will add idempotency via SHA-256 content hashing or delete-by-source before re-ingesting.



## Architecture & Design Notes

### Why chunk documents instead of embedding the whole file?
Embedding a long, multi-topic document averages unrelated concepts into a single diluted vector, which hurts retrieval accuracy and wastes LLM context window tokens.

### Chunk size & overlap tradeoffs
- **Too small:** Breaks surrounding context (e.g., separating an error code from its resolution).
- **Too large:** Dilutes vector focus and reduces search precision.
- **Overlap:** Repeats boundary tokens so sentences aren't cut in half, at the cost of slightly higher storage usage and extra embedding API calls.

### Why attach metadata (`documentId`, `source`, `chunkIndex`)?
- **Citations:** Lets RAG responses reference the exact source file and chunk position.<br>
  <span style="color: grey; background-color:#FFF5D9;">Because each chunk has `source` (the filename) and `chunkIndex` (its position), the AI can tell the user, *"I got this answer from runbook.md, section 2."* This builds trust and lets people check the original file.</span>
- **Lifecycle management:** Makes it possible to delete or update specific chunks when a document is re-uploaded.<br>
  <span style="color: grey; background-color:#FFF5D9;">If you edit a file and upload it again, you need to remove the old version. Without `documentId` or `source` attached, you wouldn't know which chunks belong to that file – you'd be stuck with outdated or duplicate text in your database.</span>
- **Access control & filtering:** Supports metadata-based filtering (e.g., per-tenant or per-department security).<br>
  <span style="color: grey; background-color:#FFF5D9;">If different teams or customers share the same database, you can tag chunks with labels like department: HR or tenantId: CompanyA. When someone searches, you filter by those tags so the AI only pulls chunks that person is allowed to see.</span>

### Common ingestion pipeline failure modes
- **Scanned PDFs:** Yield empty text without an OCR pre-processing step.
- **Complex formatting:** Tables and code blocks can lose structure during raw text extraction.
- **Duplicate uploads:** Pollute `topK` similarity search results if idempotency isn't enforced.
- **Memory exhaustion:** Synchronous in-memory parsing of very large files can trigger `OutOfMemoryError`.
- **API throttling:** Bursting large chunk batches can hit embedding provider rate limits (`429`).
