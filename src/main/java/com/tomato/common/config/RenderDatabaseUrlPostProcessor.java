package com.tomato.common.config;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.util.StringUtils;

/**
 * Normalizes Render/Neon-style DATABASE_URL (postgres://user:pass@host:port/db)
 * and REDIS_URL into Spring Boot properties when explicit SPRING_* env vars are absent.
 */
public class RenderDatabaseUrlPostProcessor implements EnvironmentPostProcessor {

    private static final String PROPERTY_SOURCE_NAME = "renderUrlNormalization";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Map<String, Object> overrides = new HashMap<>();

        String explicitJdbcUrl = environment.getProperty("SPRING_DATASOURCE_URL");
        String databaseUrl = environment.getProperty("DATABASE_URL");
        if (!StringUtils.hasText(explicitJdbcUrl) && StringUtils.hasText(databaseUrl)) {
            if (databaseUrl.startsWith("postgres://") || databaseUrl.startsWith("postgresql://")) {
                parsePostgresUrl(databaseUrl, overrides);
            } else if (databaseUrl.startsWith("jdbc:postgresql://")) {
                overrides.put("spring.datasource.url", databaseUrl);
            }
        }

        String explicitRedisUrl = environment.getProperty("SPRING_DATA_REDIS_URL");
        String redisUrl = environment.getProperty("REDIS_URL");
        if (!StringUtils.hasText(explicitRedisUrl) && StringUtils.hasText(redisUrl)) {
            overrides.put("spring.data.redis.url", redisUrl);
        }

        if (!overrides.isEmpty()) {
            environment.getPropertySources().addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME, overrides));
        }
    }

    static void parsePostgresUrl(String rawUrl, Map<String, Object> target) {
        String normalized = rawUrl.startsWith("postgres://")
                ? "postgresql://" + rawUrl.substring("postgres://".length())
                : rawUrl;
        URI uri = URI.create(normalized);

        String host = uri.getHost();
        if (!StringUtils.hasText(host)) {
            throw new IllegalArgumentException("DATABASE_URL is missing host");
        }

        int port = uri.getPort() > 0 ? uri.getPort() : 5432;
        String path = StringUtils.hasText(uri.getRawPath()) ? uri.getRawPath() : "/postgres";
        String query = StringUtils.hasText(uri.getRawQuery()) ? "?" + uri.getRawQuery() : "";

        target.put("spring.datasource.url", "jdbc:postgresql://" + host + ":" + port + path + query);

        String userInfo = uri.getRawUserInfo();
        if (StringUtils.hasText(userInfo)) {
            int separatorIndex = userInfo.indexOf(':');
            if (separatorIndex >= 0) {
                target.put("spring.datasource.username", decode(userInfo.substring(0, separatorIndex)));
                target.put("spring.datasource.password", decode(userInfo.substring(separatorIndex + 1)));
            } else {
                target.put("spring.datasource.username", decode(userInfo));
            }
        }
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }
}
