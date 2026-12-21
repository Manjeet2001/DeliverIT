package com.tomato.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RenderDatabaseUrlPostProcessorTest {

    @Test
    void parsesPostgresUrlWithCredentialsPortAndQuery() {
        Map<String, Object> target = new HashMap<>();
        RenderDatabaseUrlPostProcessor.parsePostgresUrl(
                "postgres://tomato:p%40ssword@db.internal:5433/tomato_prod?sslmode=require",
                target
        );

        assertThat(target.get("spring.datasource.url"))
                .isEqualTo("jdbc:postgresql://db.internal:5433/tomato_prod?sslmode=require");
        assertThat(target.get("spring.datasource.username")).isEqualTo("tomato");
        assertThat(target.get("spring.datasource.password")).isEqualTo("p@ssword");
    }

    @Test
    void defaultsPortTo5432WhenOmitted() {
        Map<String, Object> target = new HashMap<>();
        RenderDatabaseUrlPostProcessor.parsePostgresUrl(
                "postgresql://user:secret@host.neon.tech/neondb",
                target
        );

        assertThat(target.get("spring.datasource.url"))
                .isEqualTo("jdbc:postgresql://host.neon.tech:5432/neondb");
        assertThat(target.get("spring.datasource.username")).isEqualTo("user");
        assertThat(target.get("spring.datasource.password")).isEqualTo("secret");
    }
}
