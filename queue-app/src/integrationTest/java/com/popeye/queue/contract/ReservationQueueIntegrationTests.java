package com.popeye.queue.contract;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.popeye.backend.queue.QueueControlRepository;
import com.popeye.queue.QueueApplication;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = QueueApplication.class, webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT,
        properties = {"spring.autoconfigure.exclude=" + QueueContractSupport.EXCLUDE_DB,
                "management.health.redis.enabled=false", "popeye.queue.global-capacity=2"})
@AutoConfigureMockMvc
@Import(ReservationQueueIntegrationTests.ClaimProxyConfiguration.class)
class ReservationQueueIntegrationTests extends QueueWorkflowSupport {

    @TestConfiguration(proxyBeanMethods = false)
    static class ClaimProxyConfiguration {
        @Bean
        static BeanFactoryPostProcessor routeQueueToCoreThroughProxy(ConfigurableEnvironment environment) {
            return factory -> environment.getPropertySources().addFirst(new MapPropertySource("claim-test-proxy",
                    Map.of("popeye.queue.core-base-url", "http://127.0.0.1:" + ClaimProxy.SERVER.getAddress().getPort())));
        }
    }

    @DynamicPropertySource
    static void queueHttpPort(DynamicPropertyRegistry properties) {
        properties.add("server.port", () -> servers().queuePort);
    }

    @Test
    void listsSlotsBeforeStartingTheTimerAndRejectsAnotherMembersToken() throws Exception {
        var entry = ready(member);
        String token = entry.path("entryToken").asString();

        expect(timeSlots(member, token), 200, "TIME_SLOT_LIST");
        expect(timeSlots(other, token), 403, "NOT_ENTERED");
        assertTrue(state(member, popup, "ENTRY_GRANTED").path("entry").path("startedAt").isNull());

        CLOCK.set(NOW.plusSeconds(360));
        expect(timeSlots(member, token), 403, "ENTRY_EXPIRED");
    }

    @Test
    void commitsOnceAndReplaysAfterTheQueueBecomesUnavailable() throws Exception {
        String token = ready(member).path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        String key = UUID.randomUUID().toString();
        ready(other);
        long waiting = user();
        ticket(waiting);
        tick();
        state(waiting, popup, "QUEUE_WAITING");

        var first = expect(book(member, token, key, slot), 201, "RESERVATION_CONFIRMED");
        assertEquals(1, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
        assertEquals(1, claims(member, "COMMITTED"));
        assertEquals(1, scalar("SELECT COUNT(*) FROM queue_outbox WHERE popup_id=? AND member_id=? AND delivered_at IS NULL", popup, member));
        assertEquals(first.path("data").path("reservationId"),
                state(member, popup, "RESERVATION_CONFIRMED").path("reservationId"));
        tick();
        state(waiting, popup, "QUEUE_READY");

        CLOCK.set(NOW.plusSeconds(300));
        servers().redis("FLUSHDB");
        var replay = expect(book(member, token, key, slot), 200, "RESERVATION_CONFIRMED");
        assertEquals(first, replay);
        expect(book(member, token, key, slot + 1), 409, "IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void rejectsNewBookingsBeforeStartAndAtTheExactDeadline() throws Exception {
        String token = ready(member).path("entryToken").asString();
        String key = UUID.randomUUID().toString();
        expect(book(member, token, key, slot), 409, "ENTRY_NOT_STARTED");

        success(start(member, popup, token), 200, "ENTRY_STARTED");
        CLOCK.set(NOW.plusSeconds(300));
        expect(book(member, token, key, slot), 403, "ENTRY_EXPIRED");
        assertEquals(0, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
        assertEquals(0, claims(member, "PENDING"));
    }

    @Test
    void aClaimAcceptedBeforeExpiryCanFinishAfterExpiryWithTheSameKey() throws Exception {
        String token = ready(member).path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        String key = UUID.randomUUID().toString();
        CLOCK.set(NOW.plusSeconds(300).minusNanos(1));
        invoke("queueReservationLifecycle", "beginReservation", member, popup, token, key, CLOCK.instant());

        CLOCK.set(NOW.plusSeconds(300));
        tick();
        expect(timeSlots(member, token), 403, "ENTRY_EXPIRED");
        expect(book(member, token, key, slot), 201, "RESERVATION_CONFIRMED");
        assertEquals(1, claims(member, "COMMITTED"));
    }

    @Test
    void lastSeatGoesToOneMemberAndFailedClaimsAllowASecondAttempt() throws Exception {
        var firstToken = ready(member).path("entryToken").asString();
        var secondToken = ready(other).path("entryToken").asString();
        success(start(member, popup, firstToken), 200, "ENTRY_STARTED");
        success(start(other, popup, secondToken), 200, "ENTRY_STARTED");
        insert("INSERT INTO popup_slots(popup_id,starts_at,ends_at,capacity,booked_count) "
                + "SELECT popup_id,DATE_ADD(starts_at, INTERVAL 1 HOUR),DATE_ADD(ends_at, INTERVAL 1 HOUR),2,1 "
                + "FROM popup_slots WHERE id=?", slot);
        try (var connection = servers().connection(); var update = connection.prepareStatement(
                "UPDATE popup_slots SET capacity=1 WHERE id=?")) {
            update.setLong(1, slot);
            update.executeUpdate();
        }

        var arrivals = new AtomicInteger();
        var results = concurrently(2, () -> {
            boolean first = arrivals.getAndIncrement() == 0;
            long user = first ? member : other;
            String token = first ? firstToken : secondToken;
            return new Attempt(user, token, book(user, token, UUID.randomUUID().toString(), slot));
        });
        assertEquals(List.of(201, 409), results.stream().map(result -> result.response().statusCode()).sorted().toList());
        var denied = results.stream().filter(result -> result.response().statusCode() == 409).findFirst().orElseThrow();
        expect(denied.response(), 409, "SLOT_SOLD_OUT");
        assertEquals(1, claims(denied.member(), "FAILED"));
        assertEquals(0, claims(denied.member(), "PENDING"));
        assertEquals(1, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));

        long otherSlot = scalar("SELECT id FROM popup_slots WHERE popup_id=? AND id<>?", popup, slot);
        expect(book(denied.member(), denied.token(), UUID.randomUUID().toString(), otherSlot), 201, "RESERVATION_CONFIRMED");
    }

    @Test
    void concurrentBookingsInDifferentSlotsCommitBothQueueClaims() throws Exception {
        long otherSlot = insert("INSERT INTO popup_slots(popup_id,starts_at,ends_at,capacity,booked_count) "
                + "SELECT popup_id,DATE_ADD(starts_at, INTERVAL 1 HOUR),DATE_ADD(ends_at, INTERVAL 1 HOUR),2,0 "
                + "FROM popup_slots WHERE id=?", slot);
        String firstToken = ready(member).path("entryToken").asString();
        String secondToken = ready(other).path("entryToken").asString();
        success(start(member, popup, firstToken), 200, "ENTRY_STARTED");
        success(start(other, popup, secondToken), 200, "ENTRY_STARTED");

        var arrivals = new AtomicInteger();
        var bookedSlots = concurrently(2, () -> {
            boolean first = arrivals.getAndIncrement() == 0;
            var response = first ? book(member, firstToken, UUID.randomUUID().toString(), slot)
                    : book(other, secondToken, UUID.randomUUID().toString(), otherSlot);
            return expect(response, 201, "RESERVATION_CONFIRMED").path("data").path("slotId").asLong();
        });

        assertEquals(List.of(slot, otherSlot), bookedSlots.stream().sorted().toList());
        assertEquals(1, claims(member, "COMMITTED"));
        assertEquals(1, claims(other, "COMMITTED"));
        assertEquals(1, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
        assertEquals(1, scalar("SELECT booked_count FROM popup_slots WHERE id=?", otherSlot));
        assertEquals(2, scalar("SELECT COUNT(*) FROM reservations WHERE popup_id=?", popup));
    }

    @Test
    void databaseRollbackClearsTheClaimAndAllowsTheSameKeyToRetry() throws Exception {
        String token = ready(member).path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        String key = UUID.randomUUID().toString();

        try (var connection = servers().connection(); var statement = connection.createStatement()) {
            statement.execute("CREATE TRIGGER reject_reservation_test BEFORE INSERT ON reservations FOR EACH ROW "
                    + "SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'test rollback'");
            try {
                expect(book(member, token, key, slot), 500, "INTERNAL_ERROR");
            } finally {
                statement.execute("DROP TRIGGER reject_reservation_test");
            }
        }
        assertEquals(0, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
        assertEquals(1, claims(member, "FAILED"));

        expect(book(member, token, key, slot), 201, "RESERVATION_CONFIRMED");
        assertEquals(1, claims(member, "COMMITTED"));
        assertEquals(1, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
    }

    @Test
    void concurrentRequestsWithTheSameKeyShareOneCommittedReservation() throws Exception {
        String token = ready(member).path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        String key = UUID.randomUUID().toString();

        var results = concurrently(2, () -> book(member, token, key, slot));
        assertEquals(List.of(200, 201), results.stream().map(HttpResponse::statusCode).sorted().toList());
        var first = JSON.readTree(results.getFirst().body()).path("data").path("reservationId");
        assertEquals(first, JSON.readTree(results.getLast().body()).path("data").path("reservationId"));
        assertEquals(1, claims(member, "COMMITTED"));
        assertEquals(1, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
    }

    @Test
    void admissionWorkerReconcilesADurableFailureWhenNotificationWasMissed() throws Exception {
        String token = ready(member).path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        String key = UUID.randomUUID().toString();
        String claim = (String) invoke("queueReservationLifecycle", "beginReservation", member, popup, token, key, CLOCK.instant());
        assertTrue(core.getBean(com.popeye.backend.queue.QueueControlRepository.class).failClaim(UUID.fromString(claim)));

        tick();
        expect(book(member, token, key, slot), 201, "RESERVATION_CONFIRMED");
        assertEquals(1, claims(member, "FAILED"));
        assertEquals(1, claims(member, "COMMITTED"));
    }

    @Test
    void queueOutageFailsClosedBeforeTouchingInventory() throws Exception {
        String token = ready(member).path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        servers().redis("FLUSHDB");

        expect(timeSlots(member, token), 503, "SERVICE_BUSY");
        expect(book(member, token, UUID.randomUUID().toString(), slot), 503, "SERVICE_BUSY");
        assertEquals(0, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
        assertEquals(0, claims(member, "PENDING"));
    }

    private record Attempt(long member, String token, HttpResponse<String> response) {}

    @Test
    void completionDoesNotWaitForAnotherMembersLockedPendingClaim() throws Exception {
        // Given: A is already committed, while B holds its claim lock inside a reservation transaction.
        var control = core.getBean(QueueControlRepository.class);
        expect(book(member, startedToken(), UUID.randomUUID().toString(), slot), 201, "RESERVATION_CONFIRMED");
        var saved = control.reservation(member, popup);
        var pending = new QueueControlRepository.Claim(generationMarker(), other, popup,
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), CLOCK.instant());
        control.recordClaim(pending);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor(); var writer = servers().connection()) {
            writer.setAutoCommit(false);
            try (var lock = writer.prepareStatement(
                    "SELECT claim_id FROM queue_reservation_claims WHERE claim_id=? FOR UPDATE")) {
                lock.setString(1, pending.claimId());
                try (var rows = lock.executeQuery()) { assertTrue(rows.next()); }
                // When: A's duplicate notification must finish before B releases the row.
                var result = executor.submit(() -> control.committed(member, popup, saved.ticketId(),
                        UUID.randomUUID().toString(), saved.reservationId()));
                assertTrue(result.get(3, TimeUnit.SECONDS));
            } finally {
                writer.rollback();
            }
            // Then: the notification did not change B's pending claim.
            assertEquals(1, claims(other, "PENDING"));
        } finally {
            control.failClaim(UUID.fromString(pending.claimId()));
        }
    }

    @Test
    void completionRepairsOnlyMatchingPendingClaimsAfterVerifyingTheReservation() throws Exception {
        // Given: a matching attempt still needs reconciliation after the reservation was saved.
        var control = core.getBean(QueueControlRepository.class);
        expect(book(member, startedToken(), UUID.randomUUID().toString(), slot), 201, "RESERVATION_CONFIRMED");
        var saved = control.reservation(member, popup);
        String entry = UUID.randomUUID().toString();
        var pending = new QueueControlRepository.Claim(generationMarker(), member, popup, saved.ticketId(),
                entry, UUID.randomUUID().toString(), UUID.randomUUID().toString(), CLOCK.instant());
        control.recordClaim(pending);
        try {
            // When: mismatched identifiers must not settle the attempt.
            assertFalse(control.committed(member, popup, saved.ticketId(), entry, "0"));
            assertFalse(control.committed(member, popup, UUID.randomUUID().toString(), entry, saved.reservationId()));
            assertTrue(control.committed(member, popup, saved.ticketId(), UUID.randomUUID().toString(), saved.reservationId()));
            assertEquals(1, claims(member, "PENDING"));
            // Then: the valid notification and its replay preserve both committed attempts.
            assertTrue(control.committed(member, popup, saved.ticketId(), entry, saved.reservationId()));
            assertTrue(control.committed(member, popup, saved.ticketId(), entry, saved.reservationId()));
            assertEquals(2, claims(member, "COMMITTED"));
            assertEquals(0, claims(member, "PENDING"));
        } finally {
            control.failClaim(UUID.fromString(pending.claimId()));
        }
    }

    @Test
    void completedTicketBeginReplaysOriginalClaimAndBookingNeverDuplicates() throws Exception {
        // Given: a real booking has committed and its queue completion notification has been delivered.
        var entry = ready(member);
        String token = entry.path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        String key = UUID.randomUUID().toString();
        var first = expect(book(member, token, key, slot), 201, "RESERVATION_CONFIRMED");
        assertEquals(1, claims(member, "COMMITTED"));
        String originalClaim;
        try (var connection = servers().connection(); var query = connection.prepareStatement(
                "SELECT claim_id FROM queue_reservation_claims WHERE member_id=? AND request_key=? AND status='COMMITTED'")) {
            query.setLong(1, member); query.setString(2, key);
            try (var rows = query.executeQuery()) { assertTrue(rows.next()); originalClaim = rows.getString(1); }
        }
        // When: begin must replay its original claim even though the ticket is now COMPLETED.
        CLOCK.set(NOW.plusSeconds(301));
        assertEquals(originalClaim, invoke("queueReservationLifecycle", "beginReservation", member, popup, token, key, CLOCK.instant()));
        var replay = expect(book(member, token, key, slot), 200, "RESERVATION_CONFIRMED");
        var anotherKey = expect(book(member, token, UUID.randomUUID().toString(), slot), 200, "RESERVATION_CONFIRMED");
        // Then: replay and a new request for an already reserved popup keep the original reservation and inventory.
        assertEquals(first, replay); assertEquals(first, anotherKey);
        assertEquals(1, scalar("SELECT COUNT(*) FROM reservations WHERE user_id=? AND popup_id=?", member, popup));
        assertEquals(1, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
        assertEquals(1, claims(member, "COMMITTED")); assertEquals(0, claims(member, "PENDING"));
    }

    @Test
    void interruptedBeforeMysqlRegistrationReleasesExactlyOneSlotAndRejectsDelayedRegistration() throws Exception {
        var entry = ready(member);
        String token = entry.path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        String generation = generationMarker();
        String key = UUID.randomUUID().toString();

        try (var interrupted = ClaimProxy.interrupt(false)) {
            expect(book(member, token, key, slot), 503, "SERVICE_BUSY");
            String registration = interrupted.body.get(5, TimeUnit.SECONDS);
            assertEquals(0, claims(member, "PENDING"));
            assertEquals(1L, servers().redis("SCARD", "{popeye-queue}:" + generation + ":active"));

            CLOCK.set(NOW.plusSeconds(20));
            var otherEntry = ready(other);
            success(start(other, popup, otherEntry.path("entryToken").asString()), 200, "ENTRY_STARTED");
            long waiting = user();
            long extra = user();
            ticket(waiting);
            ticket(extra);

            CLOCK.set(NOW.plusSeconds(300));
            for (int attempt = 0; attempt < 2; attempt++) {
                tick();
                state(member, popup, "ENTRY_EXPIRED");
                state(waiting, popup, "QUEUE_READY");
                state(extra, popup, "QUEUE_WAITING");
                assertEquals(2L, servers().redis("SCARD", "{popeye-queue}:" + generation + ":active"));
                assertEquals(503, internal("claims", registration).statusCode());
            }
            expect(book(member, token, key, slot), 403, "ENTRY_EXPIRED");
            assertEquals(0, claims(member, "PENDING"));
            assertEquals(0, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));

            CLOCK.set(NOW.plusSeconds(4 * 86400));
            tick();
            assertEquals(0L, servers().redis("EXISTS", "{popeye-queue}:" + generation + ":tickets:" + popup));
        }
    }

    @Test
    void mysqlRegistrationWithLostResponseExpiresAndOldFailureCannotClearARetry() throws Exception {
        String token = ready(member).path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        String key = UUID.randomUUID().toString();

        try (var interrupted = ClaimProxy.interrupt(true)) {
            expect(book(member, token, key, slot), 503, "SERVICE_BUSY");
            String registration = interrupted.body.get(5, TimeUnit.SECONDS);
            var original = JSON.readTree(registration);
            try {
                assertEquals(1, claims(member, "PENDING"));
                CLOCK.set(NOW.plusSeconds(29));
                tick();
                assertEquals(1, claims(member, "PENDING"));

                CLOCK.set(NOW.plusSeconds(30));
                tick();
                assertEquals(1, claims(member, "FAILED"));
                assertEquals(503, internal("claims", registration).statusCode());
                String delayedBegin = JSON.writeValueAsString(Map.of("memberId", member, "popupId", popup,
                        "entryToken", token, "requestKey", key, "receivedAt", NOW));
                assertEquals(503, queueInternal("begin", delayedBegin).statusCode());

                String retry = (String) invoke("queueReservationLifecycle", "beginReservation",
                        member, popup, token, key, CLOCK.instant());
                assertNotEquals(retry, original.path("claimId").asString());
                for (int attempt = 0; attempt < 2; attempt++) {
                    assertEquals(200, queueInternal("failed", registration).statusCode());
                    tick();
                }
                assertEquals(retry, invoke("queueReservationLifecycle", "beginReservation",
                        member, popup, token, key, CLOCK.instant()));
                expect(book(member, token, key, slot), 201, "RESERVATION_CONFIRMED");
                assertEquals(1, claims(member, "COMMITTED"));
                assertEquals(1, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
            } finally {
                failPendingClaims();
            }
        }
    }

    @Test
    void aRegistrationResponseDeliveredAfterTheProcessingDeadlineCannotCommit() throws Exception {
        String token = startedToken();
        String key = UUID.randomUUID().toString();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor();
             var delayed = ClaimProxy.delayResponse()) {
            var response = executor.submit(() -> book(member, token, key, slot));
            delayed.body.get(5, TimeUnit.SECONDS);
            try {
                assertEquals(1, claims(member, "PENDING"));
                CLOCK.set(NOW.plusSeconds(30));
                delayed.releaseResponse();
                expect(response.get(5, TimeUnit.SECONDS), 503, "SERVICE_BUSY");
                assertEquals(1, claims(member, "FAILED"));
                assertEquals(0, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
                assertEquals(0, scalar("SELECT COUNT(*) FROM reservations WHERE user_id=? AND popup_id=?", member, popup));
            } finally {
                failPendingClaims();
            }
        }
    }

    @Test
    void aWriterHoldingTheClaimLockCanFinishAfterTheProcessingDeadline() throws Exception {
        String token = startedToken();
        String key = UUID.randomUUID().toString();
        String pause = "queue-test-pause-" + member;
        String writing = "queue-test-writing-" + member;
        try (var connection = servers().connection(); var statement = connection.createStatement();
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            statement.execute("DO GET_LOCK('" + pause + "', 0)");
            statement.execute("""
                    CREATE TRIGGER hold_reservation_test BEFORE INSERT ON reservations FOR EACH ROW
                    BEGIN
                        DO GET_LOCK('%s', 0);
                        DO GET_LOCK('%s', 10);
                        DO RELEASE_LOCK('%s');
                        DO RELEASE_LOCK('%s');
                    END
                    """.formatted(writing, pause, pause, writing));
            var response = executor.submit(() -> book(member, token, key, slot));
            try {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (scalar("SELECT IS_USED_LOCK(?) IS NULL", writing) == 1) {
                    assertTrue(System.nanoTime() < deadline, "Writer did not reach the reservation insert");
                    Thread.sleep(10);
                }
                CLOCK.set(NOW.plusSeconds(30));
                tick();
                assertEquals(1, claims(member, "PENDING"));
                assertEquals(0, claims(member, "FAILED"));

                statement.execute("DO RELEASE_LOCK('" + pause + "')");
                expect(response.get(5, TimeUnit.SECONDS), 201, "RESERVATION_CONFIRMED");
                tick();
                assertEquals(1, claims(member, "COMMITTED"));
                assertEquals(1, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
            } finally {
                statement.execute("DO RELEASE_LOCK('" + pause + "')");
                statement.execute("DROP TRIGGER hold_reservation_test");
                failPendingClaims();
            }
        }
    }

    @Test
    void manualRecoverySettlesExpiredMysqlOnlyClaimWhileRedisIsUnavailable() throws Exception {
        String token = ready(member).path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        String key = UUID.randomUUID().toString();
        invoke("queueReservationLifecycle", "beginReservation", member, popup, token, key, CLOCK.instant());
        String generation = generationMarker();
        assertEquals(1, claims(member, "PENDING"));

        servers().loseRedis();
        servers().stopRedis();
        try {
            assertEquals(503, internal("recover", "{}").statusCode());
            assertEquals(1, claims(member, "PENDING"));

            CLOCK.set(NOW.plusSeconds(30));
            var recovered = internal("recover", "{}");
            assertEquals(200, recovered.statusCode(), recovered.body());
            assertEquals(0, claims(member, "PENDING"));
            assertEquals(1, claims(member, "FAILED"));
        } finally {
            servers().startRedis();
            failPendingClaims();
            resume();
        }

        assertNotEquals(generation, generationMarker());
        state(member, popup, "NOT_QUEUED");
        expect(book(member, token, key, slot), 403, "NOT_ENTERED");
        expect(book(member, startedToken(), key, slot), 201, "RESERVATION_CONFIRMED");
    }

    private String startedToken() throws Exception {
        String token = ready(member).path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        return token;
    }

    private String generationMarker() throws Exception {
        return (String) servers().redis("GET", "{popeye-queue}:generation");
    }

    private HttpResponse<String> internal(String operation, String body) throws Exception {
        return core("POST", "/internal/queue/" + operation, 0,
                Map.of("X-Internal-Secret", "queue-contract-test-only", "Content-Type", "application/json"), body);
    }

    private HttpResponse<String> queueInternal(String operation, String body) throws Exception {
        var uri = URI.create("http://127.0.0.1:" + servers().queuePort + "/internal/queue/reservations/" + operation);
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5))
                .header("X-Internal-Secret", "queue-contract-test-only").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void failPendingClaims() throws Exception {
        try (var connection = servers().connection(); var statement = connection.prepareStatement(
                "UPDATE queue_reservation_claims SET status='FAILED' WHERE member_id=? AND status='PENDING'")) {
            statement.setLong(1, member);
            statement.executeUpdate();
        }
    }

    /** Forwards real requests and withholds only the selected claim response until the caller times out. */
    private static final class ClaimProxy implements AutoCloseable {
        private static final AtomicReference<ClaimProxy> NEXT = new AtomicReference<>();
        private static final HttpServer SERVER = start();
        private final CompletableFuture<String> body = new CompletableFuture<>();
        private final CompletableFuture<Boolean> release = new CompletableFuture<>();
        private final boolean forward;

        private ClaimProxy(boolean forward) { this.forward = forward; }

        static ClaimProxy interrupt(boolean forward) { return install(forward); }
        static ClaimProxy delayResponse() { return install(true); }

        private static ClaimProxy install(boolean forward) {
            var proxy = new ClaimProxy(forward);
            assertTrue(NEXT.compareAndSet(null, proxy));
            return proxy;
        }

        private static HttpServer start() {
            try {
                var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                var executor = Executors.newVirtualThreadPerTaskExecutor();
                server.setExecutor(executor);
                var http = HttpClient.newHttpClient();
                server.createContext("/", exchange -> {
                    try (exchange) {
                        var uri = exchange.getRequestURI();
                        byte[] requestBody = exchange.getRequestBody().readAllBytes();
                        var interruption = uri.getPath().equals("/internal/queue/claims") ? NEXT.getAndSet(null) : null;
                        if (interruption != null && !interruption.forward) {
                            interruption.body.complete(new String(requestBody, StandardCharsets.UTF_8));
                            interruption.release.orTimeout(15, TimeUnit.SECONDS).join();
                        } else {
                            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + servers().corePort + uri))
                                    .timeout(Duration.ofSeconds(5)).header("X-Internal-Secret", "queue-contract-test-only")
                                    .header("Content-Type", "application/json")
                                    .method(exchange.getRequestMethod(), requestBody.length == 0
                                            ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(requestBody));
                            var response = http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
                            if (interruption != null) {
                                if (response.statusCode() != 200) {
                                    interruption.body.completeExceptionally(new IOException("Claim registration returned " + response.statusCode()));
                                    return;
                                }
                                interruption.body.complete(new String(requestBody, StandardCharsets.UTF_8));
                                if (!interruption.release.orTimeout(15, TimeUnit.SECONDS).join()) return;
                            }
                            exchange.sendResponseHeaders(response.statusCode(), response.body().length == 0 ? -1 : response.body().length);
                            exchange.getResponseBody().write(response.body());
                        }
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                    }
                });
                server.start();
                Runtime.getRuntime().addShutdownHook(new Thread(() -> { server.stop(0); executor.shutdownNow(); }));
                return server;
            } catch (IOException exception) {
                throw new IllegalStateException(exception);
            }
        }

        void releaseResponse() { release.complete(true); }

        @Override public void close() {
            NEXT.compareAndSet(this, null);
            release.complete(false);
        }
    }

    private long claims(long user, String status) throws Exception {
        return scalar("SELECT COUNT(*) FROM queue_reservation_claims WHERE member_id=? AND status=?", user, status);
    }

    private HttpResponse<String> timeSlots(long user, String token) throws Exception {
        return core("GET", "/api/popups/" + popup + "/time-slots", user, Map.of("X-Entry-Token", token), null);
    }

    private HttpResponse<String> book(long user, String token, String key, long requestedSlot) throws Exception {
        return core("POST", "/api/popups/" + popup + "/reservations", user,
                Map.of("Content-Type", "application/json", "X-Entry-Token", token, "Idempotency-Key", key),
                JSON.writeValueAsString(Map.of("slotId", Long.toString(requestedSlot))));
    }

    private static JsonNode expect(HttpResponse<String> response, int status, String code) {
        assertEquals(status, response.statusCode(), response.body());
        var body = JSON.readTree(response.body());
        assertEquals(code, body.path("code").asString(), response.body());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""));
        return body;
    }
}
