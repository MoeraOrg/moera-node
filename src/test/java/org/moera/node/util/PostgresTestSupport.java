package org.moera.node.util;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;

public class PostgresTestSupport {

    public static PGSimpleDataSource dataSource() {
        var source = new PGSimpleDataSource();
        source.setURL(System.getProperty("moera.test.database"));
        if (source.getUser() == null) {
            source.setUser(System.getProperty("user.name"));
        }
        // Compiling the feed queries costs more than executing them on these small data sets.
        String options = source.getOptions();
        source.setOptions(options == null ? "-c jit=off" : "-c jit=off " + options);
        return source;
    }

    public static DataSource migratedDataSource() {
        var source = dataSource();
        new JdbcTemplate(source).execute("CREATE EXTENSION IF NOT EXISTS \"uuid-ossp\"");
        Flyway.configure().dataSource(source).load().migrate();
        return source;
    }

}
