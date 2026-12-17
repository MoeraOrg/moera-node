package org.moera.node.data;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfSystemProperty(named = "moera.test.database", matches = ".+")
class InitialRecommendationIT {

    @Test
    void filtersByLanguageAndTrimsEachGroupIndependentlyIncludingUnknown() {
        var source = new DriverManagerDataSource(
            System.getProperty("moera.test.database"), System.getProperty("user.name"), ""
        );
        new JdbcTemplate(source).execute("CREATE EXTENSION IF NOT EXISTS \"uuid-ossp\"");
        Flyway.configure().dataSource(source).load().migrate();
        var factoryBean = new LocalContainerEntityManagerFactoryBean();
        factoryBean.setDataSource(source);
        factoryBean.setManagedTypes(PersistenceManagedTypes.of(InitialRecommendation.class.getName()));
        factoryBean.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factoryBean.setJpaPropertyMap(Map.of(
            "hibernate.physical_naming_strategy", "org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl"
        ));
        factoryBean.afterPropertiesSet();
        try {
            var factory = factoryBean.getObject();
            var em = SharedEntityManagerCreator.createSharedEntityManager(factory);
            var repository = new JpaRepositoryFactory(em).getRepository(InitialRecommendationRepository.class);
            var transaction = new TransactionTemplate(new JpaTransactionManager(factory));
            transaction.executeWithoutResult(status -> {
                status.setRollbackOnly();
                em.createNativeQuery("""
                    insert into initial_recommendations (id, node_name, posting_id, language, created_at)
                    select uuid_generate_v4(), 'author_0', coalesce(lang, 'unknown') || i, lang,
                        timestamp '2020-01-01' + i * interval '1 minute'
                    from (values ('en'), ('he'), ('ru'), ('uk'), (null)) as languages(lang)
                    cross join generate_series(1, 250) as i
                    """).executeUpdate();
                save(repository, "old", "pl", "2019-01-01 00:00:00");
                save(repository, "new", "en", "2025-01-01 00:00:00");
                save(repository, "new-unknown", null, "2025-01-02 00:00:00");

                assertThat(repository.findFreshLanguages(Timestamp.valueOf("2024-12-31 00:00:00")))
                    .containsExactly("en");
                assertThat(repository.findAllBackwards(List.of(), true)).hasSize(251)
                    .extracting(InitialRecommendation::getPostingId)
                    .startsWith("new-unknown", "unknown250").endsWith("unknown1");
                assertThat(repository.findAllBackwards(List.of("en"), true)).hasSize(501)
                    .extracting(InitialRecommendation::getPostingId)
                    .startsWith("new-unknown", "new").doesNotContain("en1", "old");
                assertThat(repository.findAllBackwards(List.of("en", "pl"), true)).hasSize(502)
                    .extracting(InitialRecommendation::getPostingId).endsWith("old");
                assertThat(repository.findAllBackwards(List.of("pl"), false))
                    .extracting(InitialRecommendation::getPostingId).containsExactly("old");

                em.createNativeQuery("""
                    insert into initial_recommendations (id, node_name, posting_id, language, created_at)
                    select uuid_generate_v4(), 'author_0', 'pl' || i, 'pl', timestamp '2020-01-01'
                    from generate_series(1, 248) as i
                    """).executeUpdate();
                assertThat(repository.findFullLanguages(250)).containsExactlyInAnyOrder("en", "he", "ru", "uk");
                save(repository, "last", "pl", "2025-01-03 00:00:00");
                assertThat(repository.findFullLanguages(250)).containsExactlyInAnyOrder("en", "he", "pl", "ru", "uk");
                repository.deleteExcess(null, 250);
                assertThat(repository.findAllBackwards(List.of(), true)).hasSize(250)
                    .extracting(InitialRecommendation::getPostingId)
                    .startsWith("new-unknown", "unknown250").endsWith("unknown2");
            });
        } finally {
            factoryBean.destroy();
        }
    }

    private void save(InitialRecommendationRepository repository, String postingId, String language, String createdAt) {
        var record = new InitialRecommendation();
        record.setId(UUID.randomUUID());
        record.setNodeName("author_0");
        record.setPostingId(postingId);
        record.setLanguage(language);
        record.setCreatedAt(Timestamp.valueOf(createdAt));
        repository.save(record);
        if (language != null) {
            repository.deleteExcess(language, 250);
        }
    }

}
