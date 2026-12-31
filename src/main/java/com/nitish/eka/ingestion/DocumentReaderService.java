package com.nitish.eka.ingestion;

import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Responsible for "Extract" stage:
 * validating the uploaded file and turning raw bytes
 * into Spring AI Document objects via TikaDocumentReader
 */
@Service
public class DocumentReaderService {

    public static final Set<String> ALLOWED_EXTENSIONS = Set.of(".txt", ".md", ".pdf");

    public List<Document> read(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded file must not be empty.");
        }

        String fileName = file.getOriginalFilename();
        if (fileName == null || !hasAllowedExtension(fileName)) {
            throw new IllegalArgumentException("Unsupported file type. Allowed formats: " + ALLOWED_EXTENSIONS);
        }

        // Tika reads PDF, Markdown, TXT, etc. from Spring's Resource abstraction
        TikaDocumentReader reader = new TikaDocumentReader(file.getResource());
        List<Document> extracted = reader.get();

        List<Document> nonBlankDocuments = extracted.stream()
                .filter(doc -> doc.getText() != null && !doc.getText().isBlank())
                .toList();

        if (nonBlankDocuments.isEmpty()) {
            throw new IllegalArgumentException("No Extractable text found in '" + fileName
                    + "'. If this is a scanned PDF, OCR is required before ingestion.");
        }
        return nonBlankDocuments;
    }

    private boolean hasAllowedExtension(String filename) {
        String lower = filename.toLowerCase(Locale.ROOT);
        return ALLOWED_EXTENSIONS.stream().anyMatch(lower::endsWith);
    }
}
