package io.codesmith.doc_to_fhir.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.scheduling.annotation.EnableAsync;

import java.util.concurrent.Executors;

@Configuration
@EnableAsync
@EnableConfigurationProperties({StorageProperties.class, ExtractionProperties.class, LlmProperties.class, SecurityProperties.class, DeliveryProperties.class})
public class AsyncConfig {

    @Bean(name = "extractionTaskExecutor", destroyMethod = "close")
    java.util.concurrent.ExecutorService extractionVirtualThreadExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean(name = "extractionAsyncExecutor")
    AsyncTaskExecutor extractionAsyncExecutor() {
        return new TaskExecutorAdapter(Executors.newVirtualThreadPerTaskExecutor());
    }
}
