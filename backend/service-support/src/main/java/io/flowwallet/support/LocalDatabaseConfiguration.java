package io.flowwallet.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.zaxxer.hikari.HikariDataSource;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

/**
 * Base PostgreSQL locale du service : un serveur PostgreSQL embarqué, lancé avec le service et
 * arrêté avec lui, dont les données restent dans le dossier du service.
 *
 * <p>Chaque service a sa propre base, donc son propre serveur PostgreSQL : celle de la passerelle
 * n'est pas celle du serveur de workflows. Activée par {@code flowwallet.database.data-dir} ;
 * sans ce réglage, le service utilise la source de données Spring habituelle
 * ({@code spring.datasource.*}), ce qui sera le cas au déploiement.
 */
@Configuration
@ConditionalOnProperty("flowwallet.database.data-dir")
public class LocalDatabaseConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(LocalDatabaseConfiguration.class);

    @Bean(destroyMethod = "close")
    EmbeddedPostgres embeddedPostgres(
            @Value("${flowwallet.database.data-dir}") Path dataDir,
            @Value("${flowwallet.database.port:0}") int port) {
        try {
            Files.createDirectories(dataDir);
            stopLeftover(dataDir);
            EmbeddedPostgres.Builder builder =
                    EmbeddedPostgres.builder().setDataDirectory(dataDir).setCleanDataDirectory(false);
            if (port != 0) {
                builder.setPort(port);
            }
            return builder.start();
        } catch (IOException e) {
            throw new UncheckedIOException("base locale impossible à démarrer dans " + dataDir, e);
        }
    }

    @Bean(destroyMethod = "close")
    DataSource dataSource(EmbeddedPostgres postgres) {
        HikariDataSource pool = new HikariDataSource();
        pool.setDataSource(postgres.getPostgresDatabase());
        pool.setMaximumPoolSize(8);
        return pool;
    }

    /**
     * Arrête le serveur PostgreSQL qu'un lancement précédent aurait laissé derrière lui.
     *
     * <p>Si le service a été tué brutalement, son PostgreSQL lui survit et tient encore le dossier
     * de données. Son numéro de processus est dans {@code postmaster.pid} ; on ne l'arrête que
     * s'il s'agit bien d'un processus PostgreSQL.
     */
    private static void stopLeftover(Path dataDir) throws IOException {
        Path pidFile = dataDir.resolve("postmaster.pid");
        if (!Files.exists(pidFile)) {
            return;
        }
        long pid;
        try {
            pid = Long.parseLong(Files.readAllLines(pidFile).getFirst().trim());
        } catch (RuntimeException e) {
            return;
        }
        Optional<ProcessHandle> leftover = ProcessHandle.of(pid).filter(ProcessHandle::isAlive);
        if (leftover.isEmpty()) {
            return;
        }
        String command = leftover.get().info().command().orElse("");
        if (!command.contains("postgres")) {
            return;
        }
        LOG.warn("PostgreSQL d'un lancement précédent encore actif (processus {}) : arrêt", pid);
        leftover.get().destroy();
        try {
            leftover.get().onExit().get(20, TimeUnit.SECONDS);
        } catch (Exception e) {
            leftover.get().destroyForcibly();
        }
    }
}
