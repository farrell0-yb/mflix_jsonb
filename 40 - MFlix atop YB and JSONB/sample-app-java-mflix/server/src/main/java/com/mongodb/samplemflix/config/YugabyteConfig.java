package com.mongodb.samplemflix.config;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * YugabyteDB configuration for the dual-database demo.
 *
 * <p>Creates a separate DataSource and JdbcTemplate for YugabyteDB,
 * which is used when the web UI radio button is set to "YugabyteDB".
 * The MongoDB DataSource (configured in MongoConfig) remains unchanged.
 *
 * <p>YugabyteDB is PostgreSQL wire-compatible, so we use the standard
 * PostgreSQL JDBC driver with a HikariCP connection pool.
 */
@Configuration
public class YugabyteConfig {

    private static final Logger logger = LoggerFactory.getLogger(YugabyteConfig.class);

    @Bean
    public DataSource yugabyteDataSource(
            @Value("${yugabyte.datasource.url}") String url,
            @Value("${yugabyte.datasource.username}") String username,
            @Value("${yugabyte.datasource.password}") String password) {

        logger.info("Configuring YugabyteDB DataSource: {}", url);

        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl(url);
        ds.setUsername(username);
        ds.setPassword(password);
        ds.setMaximumPoolSize(10);
        ds.setMinimumIdle(2);
        ds.setConnectionTimeout(10000);
        ds.setPoolName("yugabyte-pool");
        return ds;
    }

    @Bean
    public JdbcTemplate yugabyteJdbcTemplate(DataSource yugabyteDataSource) {
        return new JdbcTemplate(yugabyteDataSource);
    }
}
