
# Payment Gateway Service — Production Troubleshooting Runbook

## 1. Error PAY-504: Upstream Bank Timeout and Connection Pool Starvation
When the Payment Gateway returns HTTP 504 with internal code PAY-504, the root cause is usually slow bank settlement APIs holding open database transactions. In Spring Boot, keeping an `@Transactional` annotation on a method that makes an external HTTP call causes HikariCP to hold the JDBC connection for the full duration of the network wait. Under peak load (for example, UPI evening traffic), all 20 connections in the HikariCP pool get exhausted within seconds, causing unrelated checkout requests to fail with `SQLTransientConnectionException: Connection is not available, request timed out after 30000ms`.

Troubleshooting steps for PAY-504:
1. Run `SELECT pid, now() - query_start AS duration, state, query FROM pg_stat_activity WHERE state != 'idle' ORDER BY duration DESC;` on PostgreSQL to check for long-running or idle-in-transaction connections.
2. Verify Grafana HikariCP `hikaricp_connections_pending` metric. If pending threads stay above zero for more than 60 seconds, inspect recent deployments for external REST calls placed inside `@Transactional` methods.
3. Immediate mitigation: restart the affected pod to clear stuck connections only if bank latency has already recovered; otherwise enable the circuit breaker flag `payment.bank.circuit-breaker=true` to fail fast in 2 seconds instead of 30 seconds.

## 2. Error CACHE-429: Redis Out-Of-Memory and Cache Stampede
During flash sales, the Payment Gateway occasionally logs `OOM command not allowed when used memory > 'maxmemory'`. This occurs when Redis reaches its memory ceiling while configured with the `noeviction` policy, or when thousands of concurrent requests suffer a cache miss on the same merchant configuration key simultaneously (a cache stampede).

Troubleshooting steps for CACHE-429:
1. Connect to Redis and execute `INFO memory` to verify `used_memory_human` against `maxmemory_human` and check `maxmemory_policy`.
2. Run `redis-cli --bigkeys` and `MEMORY USAGE <key>` to identify oversized serialized Java DTOs or keys missing a TTL.
3. For non-critical read caches, confirm the eviction policy is `allkeys-lru` and enforce a bounded TTL with random jitter (for example, 300 seconds plus or minus 30 seconds) so cached merchant configs do not expire at the exact same millisecond.

## 3. Error AUTH-401: Intermittent Invalid JWT Signature After Deployment
If API consumers receive intermittent HTTP 401 `Invalid JWT Signature` responses right after a security rotation, check two areas. First, the Identity Provider rotates signing keys every 90 days, and service instances cache the JWKS public key set for 6 hours. Second, container clock drift greater than 60 seconds causes `nbf` (not before) or `exp` (expiration) validation failures.

Troubleshooting steps for AUTH-401:
1. Inspect the JWT header `kid` (Key ID) claim and verify that key ID exists at the Identity Provider's `/.well-known/jwks.json` endpoint.
2. Trigger a JWKS cache refresh by calling the internal actuator endpoint or performing a rolling restart of stale pods.
3. Verify NTP synchronization across nodes if only a single pod is rejecting valid tokens.

## 4. Error MQ-DLQ: RabbitMQ Settlement Consumer Poison Pill Loop
Settlement confirmation events arrive on `payment.settlement.queue`. If a malformed JSON payload or a null currency field triggers an unhandled `RuntimeException`, Spring AMQP's default behavior requeues the message immediately. That creates an infinite poison-pill loop that pegs CPU at 100% and starves valid settlement messages behind it.

Troubleshooting steps for MQ-DLQ:
1. Check the RabbitMQ management UI for high redelivery rates (`redelivered=true`) and growing queue depth on `payment.settlement.queue`.
2. Inspect application logs for repeated deserialization or `NullPointerException` stack traces carrying the same `correlationId`.
3. Ensure the listener throws `AmqpRejectAndDontRequeueException` for permanent data errors (or configures a bounded retry policy of 3 attempts) so failed messages route to `payment.settlement.dlq` for manual replay.