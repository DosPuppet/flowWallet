package io.flowwallet.workflow;

import java.security.SecureRandom;
import java.time.Clock;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import io.flowwallet.support.LocalDatabaseConfiguration;
import io.flowwallet.support.RefusalHandler;

/** Assemblage du serveur de workflows : horloge, aléa, passerelle, base locale, origines web admises. */
@Configuration
@EnableScheduling
@EnableConfigurationProperties(WorkflowProperties.class)
@Import({LocalDatabaseConfiguration.class, RefusalHandler.class})
class WorkflowConfiguration implements WebMvcConfigurer {

    private final WorkflowProperties properties;

    WorkflowConfiguration(WorkflowProperties properties) {
        this.properties = properties;
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    SecureRandom secureRandom() {
        return new SecureRandom();
    }

    /** La passerelle : le seul service que celui-ci appelle. */
    @Bean
    Gateway gateway() {
        return new HttpGateway(properties.gateway().url(), properties.gateway().accessToken());
    }

    /** Le wallet et le concepteur sont servis depuis d'autres origines que ce serveur. */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOrigins(properties.allowedOrigins().toArray(String[]::new))
                .allowedMethods("GET", "POST", "PUT")
                .allowedHeaders("Authorization", "Content-Type");
    }
}
