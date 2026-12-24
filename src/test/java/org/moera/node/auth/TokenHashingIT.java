package org.moera.node.auth;

import java.sql.Timestamp;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.moera.lib.node.types.Scope;
import org.moera.node.data.Token;
import org.moera.node.data.TokenRepository;
import org.moera.node.global.UniversalContext;
import org.moera.node.option.Options;
import org.moera.node.util.ExtendedDuration;
import org.moera.node.util.PostgresTestSupport;
import org.moera.node.util.Util;
import org.moera.node.util.WithTestDatabase;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@WithTestDatabase
class TokenHashingIT {

    private static final String SECRET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopq";
    private static final String HASH = "769e8d95aa246a02d94d48c42fb7183e531c85c41d5b3456ddb90011712d8bd7";
    private static final UUID NODE_ID = UUID.randomUUID();
    private static final UUID TOKEN_ID = UUID.randomUUID();

    private static String temporaryDatabase;
    private static JdbcTemplate jdbc;
    private static LocalContainerEntityManagerFactoryBean factoryBean;
    private static TokenRepository tokenRepository;

    @BeforeAll
    static void openDatabase() {
        String name = "token_hashing_it_" + UUID.randomUUID().toString().replace("-", "");
        new JdbcTemplate(PostgresTestSupport.dataSource()).execute("CREATE DATABASE " + name);
        temporaryDatabase = name;
        var source = PostgresTestSupport.dataSource();
        source.setDatabaseName(temporaryDatabase);
        jdbc = new JdbcTemplate(source);
        jdbc.execute("CREATE EXTENSION IF NOT EXISTS \"uuid-ossp\"");
        Flyway.configure().dataSource(source).target("319").load().migrate();
        jdbc.update(
            "INSERT INTO tokens (id, token, node_id, name, auth_scope, created_at, deadline)"
                + " VALUES (?, ?, ?, 'existing', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '1 day')",
            TOKEN_ID,
            SECRET,
            NODE_ID,
            Scope.TOKENS.getMask()
        );
        Flyway.configure().dataSource(source).load().migrate();
        factoryBean = new LocalContainerEntityManagerFactoryBean();
        factoryBean.setDataSource(source);
        factoryBean.setPackagesToScan("org.moera.node.data", "org.moera.node.model.principal");
        factoryBean.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factoryBean.setJpaPropertyMap(Map.of(
            "hibernate.physical_naming_strategy",
            "org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl"
        ));
        factoryBean.afterPropertiesSet();
        var entityManager = SharedEntityManagerCreator.createSharedEntityManager(factoryBean.getObject());
        tokenRepository = new JpaRepositoryFactory(entityManager).getRepository(TokenRepository.class);
    }

    @AfterAll
    static void closeDatabase() {
        try {
            if (factoryBean != null) {
                factoryBean.destroy();
            }
        } finally {
            if (temporaryDatabase != null) {
                new JdbcTemplate(PostgresTestSupport.dataSource()).execute("DROP DATABASE " + temporaryDatabase);
            }
        }
    }

    @Test
    void migrationReplacesTheSecretWithItsHashAndPreservesMetadata() {
        List<String> columns = jdbc.queryForList(
            "SELECT column_name FROM information_schema.columns WHERE table_name = 'tokens'",
            String.class
        );
        assertFalse(columns.contains("token"));
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM tokens WHERE id = ?", TOKEN_ID);
        assertArrayEquals(HexFormat.of().parseHex(HASH), (byte[]) row.get("token_hash"));
        assertEquals("ABCD", row.get("token_prefix"));
        assertEquals(NODE_ID, row.get("node_id"));
        assertEquals(Scope.TOKENS.getMask(), row.get("auth_scope"));
        assertNotNull(row.get("deadline"));
    }

    @Test
    void theOriginalTokenStillAuthenticatesAfterMigration() throws InvalidTokenException {
        Options options = mock(Options.class);
        when(options.getDuration("token.lifetime")).thenReturn(ExtendedDuration.parse("1d"));
        UniversalContext universalContext = mock(UniversalContext.class);
        when(universalContext.getOptions()).thenReturn(options);
        when(universalContext.isBackground()).thenReturn(true);
        var authenticationManager = new AuthenticationManager();
        ReflectionTestUtils.setField(authenticationManager, "universalContext", universalContext);
        ReflectionTestUtils.setField(authenticationManager, "tokenRepository", tokenRepository);

        Token token = authenticationManager.getToken(SECRET, NODE_ID);

        assertNotNull(token);
        assertEquals(TOKEN_ID, token.getId());
        assertEquals(Scope.TOKENS.getMask(), token.getAuthScope());

        Timestamp now = Util.now();
        assertTrue(tokenRepository.findByTokenHash(NODE_ID, TokenHash.hash(HASH), now).isEmpty());
        assertTrue(tokenRepository.findByTokenHash(UUID.randomUUID(), token.getTokenHash(), now).isEmpty());
        Timestamp afterExpiry = Timestamp.from(token.getDeadline().toInstant().plusSeconds(1));
        assertTrue(tokenRepository.findByTokenHash(NODE_ID, token.getTokenHash(), afterExpiry).isEmpty());
    }

}
