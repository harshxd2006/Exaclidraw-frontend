package com.harsh.exacollab.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;

/**
 * Ensures the durable {@code evicted_tombstone_bloom} column exists on {@code room_states}
 * when running against a PostgreSQL datasource with {@code ddl-auto=none}.
 */
@Component
public class RoomStateSchemaInitializer {

    private static final Logger log = LoggerFactory.getLogger(RoomStateSchemaInitializer.class);

    private final ObjectProvider<DataSource> dataSourceProvider;

    public RoomStateSchemaInitializer(ObjectProvider<DataSource> dataSourceProvider) {
        this.dataSourceProvider = dataSourceProvider;
    }

    @PostConstruct
    public void ensureTombstoneBloomColumn() {
        DataSource dataSource = dataSourceProvider.getIfAvailable();
        if (dataSource == null) {
            return;
        }

        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    DO $$
                    BEGIN
                        IF EXISTS (
                            SELECT 1 FROM information_schema.tables
                            WHERE table_schema = current_schema() AND table_name = 'room_states'
                        ) THEN
                            ALTER TABLE room_states
                                ADD COLUMN IF NOT EXISTS evicted_tombstone_bloom TEXT;
                        END IF;

                        IF EXISTS (
                            SELECT 1 FROM information_schema.tables
                            WHERE table_schema = current_schema() AND table_name = 'users'
                        ) THEN
                            ALTER TABLE users
                                ADD COLUMN IF NOT EXISTS enabled BOOLEAN NOT NULL DEFAULT true;
                            ALTER TABLE users
                                ADD COLUMN IF NOT EXISTS token_version BIGINT NOT NULL DEFAULT 0;
                        END IF;

                        CREATE TABLE IF NOT EXISTS revoked_tokens (
                            jti VARCHAR(64) PRIMARY KEY,
                            user_id UUID NOT NULL,
                            expires_at TIMESTAMPTZ NOT NULL,
                            revoked_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
                        );

                        CREATE INDEX IF NOT EXISTS idx_revoked_tokens_expires_at
                            ON revoked_tokens (expires_at);
                    END
                    $$;
                    """);
        } catch (Exception ex) {
            log.warn("[Schema] Could not verify evicted_tombstone_bloom column on startup: {}", ex.getMessage());
        }
    }
}

