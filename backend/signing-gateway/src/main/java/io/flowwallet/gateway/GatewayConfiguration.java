package io.flowwallet.gateway;

import java.time.Clock;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import io.flowwallet.hsm.api.HsmClient;
import io.flowwallet.support.LocalDatabaseConfiguration;
import io.flowwallet.support.RefusalHandler;

/** Assemblage de la passerelle : horloge, HSM, nœuds, base locale, lecture publique de la configuration. */
@Configuration
@EnableScheduling
@EnableConfigurationProperties(GatewayProperties.class)
@Import({LocalDatabaseConfiguration.class, RefusalHandler.class})
class GatewayConfiguration implements WebMvcConfigurer {

    private final GatewayProperties properties;

    GatewayConfiguration(GatewayProperties properties) {
        this.properties = properties;
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** Le HSM, à travers son interface HTTP : la passerelle est seule à en détenir le jeton. */
    @Bean
    HsmClient hsmClient() {
        return new HttpHsmClient(properties.hsm().url(), properties.hsm().accessToken());
    }

    @Bean(destroyMethod = "close")
    NodeRegistry nodeRegistry() {
        return new NodeRegistry(properties.networks());
    }

    /** Les deux applications lisent la configuration courante directement auprès de la passerelle. */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        String[] origins = properties.allowedOrigins().toArray(String[]::new);
        registry.addMapping("/gateway/v1/config/**").allowedOrigins(origins).allowedMethods("GET");
        registry.addMapping("/gateway/v1/config-versions").allowedOrigins(origins).allowedMethods("GET");
    }
}
