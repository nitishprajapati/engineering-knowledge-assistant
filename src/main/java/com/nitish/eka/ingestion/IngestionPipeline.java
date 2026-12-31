package com.nitish.eka.ingestion;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Responsible for (Transform + Load) Stage:
 * reads via DocumentReaderService, splits into chunks via TokenTextSplitter,
 * stamps traceability metadata onto every chunk, and writes to VectorStore.
 */
@Service
public class IngestionPipeline {

    public static final Logger LOGGER = LoggerFactory.getLogger(IngestionPipeline.class);

    private final DocumentReaderService documentReaderService;
    private final TokenTextSplitter tokenTextSplitter;
    private final VectorStore vectorStore;


    public IngestionPipeline(DocumentReaderService documentReaderService, TokenTextSplitter tokenTextSplitter, VectorStore vectorStore) {
        this.documentReaderService = documentReaderService;
        this.tokenTextSplitter = tokenTextSplitter;
        this.vectorStore = vectorStore;
    }

    public IngestionResult ingest(MultipartFile file) {
        String filename = file.getOriginalFilename() != null ? file.getOriginalFilename() : "unknown";
        String documentId = UUID.randomUUID().toString();

        // 1. EXTRACT: Parse file into raw Document(s)
        List<Document> rawDocuments = documentReaderService.read(file);

        // 2. TRANSFORM: Split into focused token-sized chunks
        List<Document> chunks = tokenTextSplitter.apply(rawDocuments);
        String ingestedAt = Instant.now().toString();

        // Enrish every chunk with source metadata for citations and debugging
        enrichChunkWithMetadata(chunks, documentId, filename, ingestedAt);

        // 3. LOAD: Generate embeddings via Gemini API and persist into PGVector
        LOGGER.info("Ingesting '{}' (documentId={}): {} chunks", filename, documentId, chunks.size());
        vectorStore.add(chunks);

        return new IngestionResult(documentId, filename, chunks.size());
    }

    private static void enrichChunkWithMetadata(List<Document> chunks, String documentId, String filename, String ingestedAt) {
        for (int i = 0; i < chunks.size(); i++) {
            Document chunk = chunks.get(i);
            chunk.getMetadata().put("documentId", documentId);
            chunk.getMetadata().put("source", filename);
            chunk.getMetadata().put("chunkIndex", i);
            chunk.getMetadata().put("totalChunks", chunks.size());
            chunk.getMetadata().put("ingestedAt", ingestedAt);
        }
    }

    public record IngestionResult(String documentId, String filename, int chunksStored) {}
}
