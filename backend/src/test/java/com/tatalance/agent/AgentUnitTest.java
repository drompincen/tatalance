package com.tatalance.agent;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class AgentUnitTest {

    @Test
    void should_parsePrefix_only_when_wellFormed() {
        assertThat(ApiKeyService.prefixOf("tlk_abc123_secret")).isEqualTo("abc123");
        assertThat(ApiKeyService.prefixOf("Bearer x")).isNull();
        assertThat(ApiKeyService.prefixOf("tlk__x")).isNull();
        assertThat(ApiKeyService.prefixOf(null)).isNull();
    }

    @Test
    void should_limitCallsPerKeyPerMinute() {
        Clock fixed = Clock.fixed(Instant.parse("2026-11-28T10:00:10Z"), ZoneOffset.UTC);
        AgentRateLimiter limiter = new AgentRateLimiter(2, fixed);
        assertThat(limiter.tryAcquire("k1")).isTrue();
        assertThat(limiter.tryAcquire("k1")).isTrue();
        assertThat(limiter.tryAcquire("k1")).isFalse();
        assertThat(limiter.tryAcquire("k2")).isTrue();
        AgentRateLimiter nextMinute = new AgentRateLimiter(2, Clock.offset(fixed, java.time.Duration.ofMinutes(1)));
        assertThat(nextMinute.tryAcquire("k1")).isTrue();
    }

    @Test
    void should_rejectOldOrReplayedOrTamperedSignatures() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-28T10:00:00Z"), ZoneOffset.UTC);
        RequestSignatureVerifier v = new RequestSignatureVerifier(clock);
        String hash = ApiKeyService.sha256("tlk_p_s");
        String ts = String.valueOf(clock.instant().getEpochSecond());
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        String sig = RequestSignatureVerifier.sign(hash, "POST", "/api/agent/tasks", ts, "n1", body);

        assertThat(v.verify(hash, "POST", "/api/agent/tasks", ts, "n1", body, sig)).isTrue();
        assertThat(v.verify(hash, "POST", "/api/agent/tasks", ts, "n1", body, sig)).as("replay").isFalse();
        String sig2 = RequestSignatureVerifier.sign(hash, "POST", "/api/agent/tasks", ts, "n2", body);
        assertThat(v.verify(hash, "POST", "/api/agent/tasks", ts, "n2", "{\"x\":1}".getBytes(), sig2)).as("tampered").isFalse();
        String old = String.valueOf(clock.instant().getEpochSecond() - 301);
        String sig3 = RequestSignatureVerifier.sign(hash, "POST", "/api/agent/tasks", old, "n3", body);
        assertThat(v.verify(hash, "POST", "/api/agent/tasks", old, "n3", body, sig3)).as("too old").isFalse();
        assertThat(v.verify(hash, "POST", "/api/agent/tasks", "abc", "n4", body, sig)).isFalse();
        assertThat(v.verify(hash, "POST", "/api/agent/tasks", ts, null, body, sig)).isFalse();
    }

    @Test
    void should_reportActiveOnly_when_notRevokedOrExpired() {
        ApiKey k = new ApiKey();
        Instant now = Instant.now();
        assertThat(k.isActive(now)).isTrue();
        k.setExpiresAt(now.minusSeconds(1));
        assertThat(k.isActive(now)).isFalse();
        k.setExpiresAt(now.plusSeconds(60));
        k.setRevokedAt(now);
        assertThat(k.isActive(now)).isFalse();
    }
}
