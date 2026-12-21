package com.kahua.tracker.config;

import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

/**
 * Provides a dedicated {@link JdbcTemplate} for the {@code tracker_audit_sealer} PostgreSQL role
 * so audit hash-chain sealing satisfies V24/V25's {@code current_user = 'tracker_audit_sealer'} trigger
 * without granting {@code UPDATE} privileges to the runtime {@code tracker_app} role.
 */
@Configuration
@Slf4j
public class AuditSealerConfig {

    @Bean(name = "auditSealerJdbcTemplate")
    public JdbcTemplate auditSealerJdbcTemplate(
            DataSource primaryDataSource,
            Environment environment,
            @Value("${tracker.audit.sealer.url:}") String sealerUrl,
            @Value("${tracker.audit.sealer.username:}") String sealerUser,
            @Value("${tracker.audit.sealer.password:}") String sealerPassword
    ) {
        boolean configured = sealerUrl != null && !sealerUrl.isBlank()
                && sealerUser != null && !sealerUser.isBlank()
                && sealerPassword != null && !sealerPassword.isBlank();

        if (configured) {
            HikariDataSource ds = new HikariDataSource();
            ds.setJdbcUrl(sealerUrl);
            ds.setUsername(sealerUser);
            ds.setPassword(sealerPassword);
            ds.setMaximumPoolSize(2);
            ds.setPoolName("AuditSealerPool");
            log.info("Configured dedicated audit sealer DataSource for user '{}'", sealerUser);
            return new JdbcTemplate(ds);
        }

        if (environment != null && environment.acceptsProfiles(Profiles.of("prod"))) {
            throw new IllegalStateException(
                    "tracker.audit.sealer.{url,username,password} must be configured in prod profile for tracker_audit_sealer role separation");
        }

        log.warn("Audit sealer credentials not configured; falling back to primary DataSource (non-prod only)");
        return new JdbcTemplate(primaryDataSource);
    }
}
