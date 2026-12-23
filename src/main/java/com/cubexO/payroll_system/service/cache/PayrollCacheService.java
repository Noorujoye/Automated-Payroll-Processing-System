package com.cubexO.payroll_system.service.cache;

import com.cubexO.payroll_system.dto.PayrollJobSummaryResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

@Service
@Slf4j
@RequiredArgsConstructor
public class PayrollCacheService {

    private static final String SUMMARY_KEY_PREFIX = "payroll:summary:";
    private static final Duration SUMMARY_TTL = Duration.ofHours(1);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public Optional<PayrollJobSummaryResponse> getCachedSummary(UUID jobId) {
        try {
            String json = redisTemplate.opsForValue().get(SUMMARY_KEY_PREFIX + jobId);
            if (json == null) {
                return Optional.empty();
            }
            return Optional.of(objectMapper.readValue(json, PayrollJobSummaryResponse.class));
        } catch (Exception ex) {
            log.warn("Redis read failed for summary jobId={}, falling back to Postgres: {}", jobId, ex.getMessage());
            return Optional.empty();
        }
    }

    public void cacheSummary(UUID jobId, PayrollJobSummaryResponse summary) {
        try {
            String json = objectMapper.writeValueAsString(summary);
            redisTemplate.opsForValue().set(SUMMARY_KEY_PREFIX + jobId, json, SUMMARY_TTL);
        } catch (Exception ex) {
            log.warn("Redis write failed for summary jobId={}: {}", jobId, ex.getMessage());
        }
    }

    public void evictSummary(UUID jobId) {
        try {
            redisTemplate.delete(SUMMARY_KEY_PREFIX + jobId);
        } catch (Exception ex) {
            log.warn("Redis evict failed for summary jobId={}: {}", jobId, ex.getMessage());
        }
    }
}