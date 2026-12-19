package org.moera.node.data;

import java.util.Map;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.moera.node.util.PostgresTestSupport;
import org.moera.node.util.Util;
import org.moera.node.util.WithTestDatabase;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@WithTestDatabase
class MediaRecognitionIT {

    private static String database;
    private static LocalContainerEntityManagerFactoryBean factoryBean;
    private static MediaFileRepository files;
    private static TransactionTemplate transaction;

    @BeforeAll
    static void migrate() {
        String name = "media_recognition_it_" + UUID.randomUUID().toString().replace("-", "");
        new JdbcTemplate(PostgresTestSupport.dataSource()).execute("CREATE DATABASE " + name);
        database = name;
        var source = PostgresTestSupport.dataSource();
        source.setDatabaseName(database);
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("CREATE EXTENSION IF NOT EXISTS \"uuid-ossp\"");
        Flyway.configure().dataSource(source).target("337").load().migrate();
        jdbc.update("""
            INSERT INTO media_files (id, mime_type, file_size, created_at, recognized_at, recognized_text) VALUES
                ('pending', 'image/jpeg', 1, now(), NULL, 'remote text'),
                ('retry', 'image/jpeg', 1, now(), NULL, 'remote text'),
                ('missing', 'image/jpeg', 1, now(), now(), NULL),
                ('empty', 'image/jpeg', 1, now(), now(), ''),
                ('good', 'image/jpeg', 1, now(), now(), '  original text  ')
            """);
        Flyway.configure().dataSource(source).load().migrate();

        factoryBean = new LocalContainerEntityManagerFactoryBean();
        factoryBean.setDataSource(source);
        factoryBean.setPackagesToScan("org.moera.node.data", "org.moera.node.model.principal");
        factoryBean.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factoryBean.setJpaPropertyMap(Map.of(
            "hibernate.physical_naming_strategy", "org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl"
        ));
        factoryBean.afterPropertiesSet();
        var factory = factoryBean.getObject();
        var em = SharedEntityManagerCreator.createSharedEntityManager(factory);
        files = new JpaRepositoryFactory(em).getRepository(MediaFileRepository.class);
        transaction = new TransactionTemplate(new JpaTransactionManager(factory));
    }

    @AfterAll
    static void closeDatabase() {
        if (factoryBean != null) {
            factoryBean.destroy();
        }
        if (database != null) {
            new JdbcTemplate(PostgresTestSupport.dataSource()).execute("DROP DATABASE " + database);
        }
    }

    @Test
    void backfillsOnlyCompletedRecognition() {
        checkBackfill("pending", null, null);
        checkBackfill("missing", RecognitionStatus.UNKNOWN, null);
        checkBackfill("empty", RecognitionStatus.UNKNOWN, null);
        checkBackfill("good", RecognitionStatus.GOOD, "  original text  ");
    }

    private void checkBackfill(String id, RecognitionStatus status, String text) {
        MediaFile file = files.findById(id).orElseThrow();
        assertEquals(status, file.getRecognitionE2Status());
        assertEquals(text, file.getRecognitionE2Text());
        assertNull(file.getRecognitionE2ErrorRatio());
        assertNull(file.getRecognitionE3Status());
    }

    @Test
    void engine2ResultSurvivesCompletionWithEngine3() {
        transaction.executeWithoutResult(status ->
            files.recordEngine2Result("retry", RecognitionStatus.GIBBERISH, "  raw text  ", 0.375)
        );
        MediaFile pending = files.findById("retry").orElseThrow();
        assertEquals(RecognitionStatus.GIBBERISH, pending.getRecognitionE2Status());
        assertNull(pending.getRecognizedAt());
        assertNull(pending.getRecognitionE3Status());
        assertEquals("remote text", pending.getRecognizedText());

        transaction.executeWithoutResult(status -> files.recordEngine3Result("retry", RecognitionStatus.GOOD));
        MediaFile recognized = files.findById("retry").orElseThrow();
        assertEquals(RecognitionStatus.GOOD, recognized.getRecognitionE3Status());
        assertNull(recognized.getRecognizedAt());
        assertEquals("remote text", recognized.getRecognizedText());

        transaction.executeWithoutResult(status -> files.recognized("retry", "final text", Util.now()));
        MediaFile completed = files.findById("retry").orElseThrow();
        assertEquals(RecognitionStatus.GIBBERISH, completed.getRecognitionE2Status());
        assertEquals("  raw text  ", completed.getRecognitionE2Text());
        assertEquals(0.375, completed.getRecognitionE2ErrorRatio());
        assertEquals(RecognitionStatus.GOOD, completed.getRecognitionE3Status());
        assertEquals("final text", completed.getRecognizedText());
        assertNotNull(completed.getRecognizedAt());
    }

}
