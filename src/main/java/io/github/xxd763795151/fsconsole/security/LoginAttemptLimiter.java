package io.github.xxd763795151.fsconsole.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 登录失败限制：同一用户名 + 来源 IP 连续失败 5 次后锁定 5 分钟。
 */
@Component
public class LoginAttemptLimiter {

    private static final int MAX_FAILURES = 5;

    private final Cache<String, AtomicInteger> failures = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(5))
            .maximumSize(10_000)
            .build();

    private static String key(String username, String ip) {
        return username + "|" + ip;
    }

    public boolean isLocked(String username, String ip) {
        AtomicInteger count = failures.getIfPresent(key(username, ip));
        return count != null && count.get() >= MAX_FAILURES;
    }

    public void onFailure(String username, String ip) {
        failures.asMap().compute(key(username, ip), (k, v) -> {
            AtomicInteger counter = v == null ? new AtomicInteger() : v;
            counter.incrementAndGet();
            return counter;
        });
    }

    public void onSuccess(String username, String ip) {
        failures.invalidate(key(username, ip));
    }
}
