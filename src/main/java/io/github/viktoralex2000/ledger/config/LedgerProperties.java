package io.github.viktoralex2000.ledger.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.Duration;

@ConfigurationProperties(prefix = "ledger")
public record LedgerProperties(
        Security security,
        Idempotency idempotency,
        Transfer transfer,
        RateLimit rateLimit,
        Outbox outbox,
        Gateway gateway,
        Fx fx,
        App app) {

    //todo Дефолтные значения. Можно пересмотреть их
    public LedgerProperties {
        if (security == null) {
            security = new Security(null, Duration.ofMinutes(30), Duration.ofDays(30), "memory");
        } else if (security.accessTokenTtl() == null || security.refreshTokenTtl() == null) {
            security = new Security(
                    security.jwtSecret(),
                    security.accessTokenTtl() != null ? security.accessTokenTtl() : Duration.ofMinutes(30),
                    security.refreshTokenTtl() != null ? security.refreshTokenTtl() : Duration.ofDays(30),
                    security.refreshTokenStore());
        }
        if (idempotency == null) idempotency = new Idempotency(Duration.ofHours(24));
        if (transfer == null) transfer = new Transfer(new BigDecimal("0"), null, null);
        if (rateLimit == null) rateLimit = new RateLimit(0, 0);
        if (outbox == null) outbox = new Outbox(1000, 50, 5);
        if (gateway == null) gateway = new Gateway(null, 2000, 5000, true);
        if (fx == null) fx = new Fx("RUB");
        if (app == null) app = new App(null, "admin@ledger.local", null);

        if (security.jwtSecret() == null || security.jwtSecret().isBlank()) {
            throw new IllegalStateException(
                    "ledger.security.jwt-secret is not set. " +
                            "Set it via environment variable LEDGER_SECURITY_JWTSECRET or application.properties. " +
                            "Do not commit secrets to the repository.");
        }
        if (security.jwtSecret().length() < 32) {
            throw new IllegalStateException(
                    "ledger.security.jwt-secret is too short: need at least 32 characters (256 bits) for HS256.");
        }
    }

    public record Security(
            String jwtSecret,
            Duration accessTokenTtl,
            Duration refreshTokenTtl,
            String refreshTokenStore) {
    }

    public record Idempotency(Duration ttl) {
    }

    public record Transfer(BigDecimal feePercent, BigDecimal minAmount, BigDecimal maxAmount) {
    }

    public record RateLimit(int loginPerMinute, int transferPerMinute) {
    }

    public record Outbox(long pollIntervalMs, int batchSize, int maxAttempts) {
    }

    public record Gateway(String baseUrl, int connectTimeoutMs, int readTimeoutMs, boolean settleAsync) {
    }

    public record Fx(String pivotCurrency) {
    }

    public record App(String feeWalletOwnerEmail, String seedAdminEmail, String seedAdminPassword) {
    }
}
