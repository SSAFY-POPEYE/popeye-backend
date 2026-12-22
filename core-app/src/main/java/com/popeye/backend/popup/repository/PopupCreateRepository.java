package com.popeye.backend.popup.repository;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import com.popeye.backend.popup.dto.PopupCreateRequest;
import com.popeye.backend.popup.domain.PopupCreationInProgress;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Repository
public class PopupCreateRepository {
    private final JdbcClient jdbc;

    public PopupCreateRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public boolean lockOwner(long owner) {
        return jdbc.sql("SELECT id FROM users WHERE id = ? FOR SHARE").param(owner)
                .query(Long.class).optional().isPresent();
    }

    public void lockRequest(long owner, UUID key) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("Popup creation request locking requires an active transaction");
        }
        var lock = jdbc.sql("""
                SELECT lock_name, GET_LOCK(lock_name, 0) AS acquired
                FROM (SELECT SHA2(CONCAT(DATABASE(), ':popup-create:', :owner, ':', :key), 256) AS lock_name) guard
                """)
                .param("owner", owner).param("key", key.toString())
                .query((row, index) -> new RequestLock(row.getString("lock_name"),
                        row.getObject("acquired", Integer.class), row.getStatement().getConnection()))
                .single();
        if (lock.acquired() == null) {
            throw new DataAccessResourceFailureException("Unable to acquire popup creation request lock");
        }
        if (lock.acquired() != 1) throw new PopupCreationInProgress();
        // MySQL named locks outlive transactions. Release on the acquiring connection after completion,
        // before Spring returns it to the pool; releasing before commit would reopen the duplicate race.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public int getOrder() { return DataSourceUtils.CONNECTION_SYNCHRONIZATION_ORDER - 1; }

            @Override
            public void afterCompletion(int status) { releaseRequestLock(lock); }
        });
    }

    private static void releaseRequestLock(RequestLock lock) {
        try (var statement = lock.connection().prepareStatement("SELECT RELEASE_LOCK(?)")) {
            statement.setString(1, lock.name());
            try (var result = statement.executeQuery()) {
                if (!result.next() || result.getInt(1) != 1) {
                    throw new SQLException("Popup creation request lock was not released");
                }
            }
        } catch (SQLException failure) {
            // A failed cleanup must not put a session still owning a named lock back into the pool.
            try { lock.connection().abort(Runnable::run); }
            catch (SQLException abortFailure) { failure.addSuppressed(abortFailure); }
            throw new DataAccessResourceFailureException("Unable to release popup creation request lock", failure);
        }
    }

    private record RequestLock(String name, Integer acquired, Connection connection) {}

    public Optional<Replay> findReplay(long owner, UUID key) {
        return jdbc.sql("""
                SELECT r.popup_id, r.request_hash, UNIX_TIMESTAMP(p.created_at) AS created_epoch
                FROM popup_create_requests r JOIN popups p ON p.id = r.popup_id
                WHERE r.owner_id = ? AND r.idempotency_key = ?
                """)
                .param(owner).param(key.toString())
                .query((row, index) -> new Replay(row.getLong("popup_id"), row.getString("request_hash"),
                        fromEpoch(row.getBigDecimal("created_epoch")))).optional();
    }

    public Instant createdAt(long popupId) {
        return jdbc.sql("SELECT UNIX_TIMESTAMP(created_at) FROM popups WHERE id = ?")
                .param(popupId).query((row, index) -> fromEpoch(row.getBigDecimal(1))).single();
    }

    public long insert(long owner, PopupCreateRequest request) {
        var generated = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO popups (owner_id, name, location, description, operation_start_date,
                    operation_ends_at, booking_opens_at, max_companions, visibility)
                VALUES (?, ?, ?, ?, ?, ?, FROM_UNIXTIME(?), ?, 'ENABLED')
                """)
                .param(owner).param(request.name()).param(request.location()).param(request.description())
                .param(request.operationStartDate())
                .param(LocalDateTime.ofInstant(request.operationEndDate().plusDays(1)
                        .atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant(), ZoneOffset.UTC))
                .param(epoch(request.bookingOpensAt())).param(request.maxCompanions()).update(generated, "id");
        long popupId = java.util.Objects.requireNonNull(generated.getKey()).longValue();
        for (var slot : request.timeSlots()) {
            jdbc.sql("""
                    INSERT INTO popup_slots (popup_id, starts_at, ends_at, capacity, booked_count)
                    VALUES (?, FROM_UNIXTIME(?), FROM_UNIXTIME(?), ?, 0)
                    """).param(popupId).param(epoch(slot.startsAt())).param(epoch(slot.endsAt()))
                    .param(slot.capacity()).update();
        }
        jdbc.sql("INSERT INTO queue_outbox(popup_id) VALUES (?)").param(popupId).update();
        return popupId;
    }

    public void record(long owner, UUID key, String hash, long popupId) {
        jdbc.sql("INSERT INTO popup_create_requests (owner_id, idempotency_key, request_hash, popup_id) VALUES (?, ?, ?, ?)")
                .param(owner).param(key.toString()).param(hash).param(popupId).update();
    }

    private static java.math.BigDecimal epoch(java.time.Instant value) {
        return java.math.BigDecimal.valueOf(value.getEpochSecond()).add(java.math.BigDecimal.valueOf(value.getNano(), 9));
    }

    private static Instant fromEpoch(java.math.BigDecimal seconds) {
        return Instant.EPOCH.plus(seconds.movePointRight(6).longValueExact(), ChronoUnit.MICROS);
    }

    public record Replay(long popupId, String hash, Instant createdAt) {}
}
