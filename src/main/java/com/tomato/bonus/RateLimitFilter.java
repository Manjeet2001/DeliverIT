package com.tomato.bonus;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.common.config.AppProperties;
import com.tomato.common.error.ApiError;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Bonus feature: atomic Redis fixed-window rate limiter.
 * Applies stricter per-user limits on /api/support/ask to protect Groq free-tier quota
 * and skips high-frequency/infra paths (location pings, webhooks, health, docs, eval hooks).
 */
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);
    private static final Pattern LOCATION_PING_PATH = Pattern.compile("^/api/riders/[^/]+/location$");
    private static final DefaultRedisScript<Long> INCR_WITH_EXPIRE = new DefaultRedisScript<>(
            "local c = redis.call('INCR', KEYS[1]) "
                    + "if c == 1 then redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1])) end "
                    + "return c",
            Long.class
    );

    private final StringRedisTemplate redisTemplate;
    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;

    public RateLimitFilter(
            StringRedisTemplate redisTemplate,
            AppProperties appProperties,
            ObjectMapper objectMapper
    ) {
        this.redisTemplate = redisTemplate;
        this.appProperties = appProperties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!appProperties.ratelimit().enabled()) {
            return true;
        }
        String path = request.getRequestURI();
        return path.startsWith("/actuator/")
                || path.startsWith("/docs")
                || path.startsWith("/swagger-ui")
                || path.startsWith("/v3/api-docs")
                || path.equals("/api/payments/webhook")
                || path.equals("/api/eval/actors")
                || LOCATION_PING_PATH.matcher(path).matches();
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String path = request.getRequestURI();
        boolean isSupport = path.equals("/api/support/ask");
        int limit = isSupport
                ? appProperties.ratelimit().supportRequestsPerMinute()
                : appProperties.ratelimit().defaultRequestsPerMinute();
        String bucket = isSupport ? "support" : "api";
        String subject = resolveSubjectKey(request);
        String redisKey = "ratelimit:" + bucket + ":" + subject;

        try {
            Long current = redisTemplate.execute(INCR_WITH_EXPIRE, List.of(redisKey), "60");
            if (current != null) {
                long remaining = Math.max(0L, limit - current);
                response.setHeader("X-RateLimit-Limit", Integer.toString(limit));
                response.setHeader("X-RateLimit-Remaining", Long.toString(remaining));

                if (current > limit) {
                    response.setHeader("Retry-After", "60");
                    response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
                    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                    objectMapper.writeValue(
                            response.getOutputStream(),
                            ApiError.of("RATE_LIMITED", "Too many requests; please retry shortly", path)
                    );
                    return;
                }
            }
        } catch (Exception ex) {
            // Fail open so transient Redis blips do not take down API traffic
            Throwable root = NestedExceptionUtils.getMostSpecificCause(ex);
            log.warn("Rate limiter skipped due to Redis error: {} (root cause: {}: {})",
                    ex.getMessage(), root.getClass().getSimpleName(), root.getMessage());
            log.debug("Rate limiter Redis failure stack trace", ex);
        }

        filterChain.doFilter(request, response);
    }

    private String resolveSubjectKey(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof Jwt jwt && jwt.getSubject() != null) {
            return "user:" + jwt.getSubject();
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return "ip:" + forwarded.split(",")[0].trim();
        }
        return "ip:" + request.getRemoteAddr();
    }
}
