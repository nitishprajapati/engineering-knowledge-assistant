package com.nitish.eka.config;

import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AiConfig {

    @Bean
    public TokenTextSplitter tokenTextSplitter(
            @Value("${eka.ingestion.chunk-size:300}") int chunkSize,
            @Value("${eka.ingestion.min-chunk-size-chars:100}") int minChunkSizeChars
    ) {

        return TokenTextSplitter.builder()
                .withChunkSize(chunkSize)
                .withMinChunkSizeChars(minChunkSizeChars)
                .withMinChunkLengthToEmbed(5)
                .withMaxNumChunks(1000)
                .withKeepSeparator(true)
                // If your pom.xml uses Spring AI 2.1.0+, you can also enable overlap:
                // .withChunkOverlap(50)
                .build();
    }
}
