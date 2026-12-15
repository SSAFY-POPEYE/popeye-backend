package com.popeye.backend.popup.repository;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import com.popeye.backend.popup.dto.PopupCreateRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class PopupCreateRepository {
    private final JdbcClient jdbc;

    public PopupCreateRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public boolean lockOwner(long owner) {
        return jdbc.sql("SELECT id FROM users WHERE id = ? FOR UPDATE").param(owner)
                .query(Long.class).optional().isPresent();
    }

    public Optional<Replay> findReplay(long owner, UUID key) {
        return jdbc.sql("SELECT popup_id, request_hash FROM popup_create_requests WHERE owner_id = ? AND idempotency_key = ?")
                .param(owner).param(key.toString())
                .query((row, index) -> new Replay(row.getLong("popup_id"), row.getString("request_hash"))).optional();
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
        return popupId;
    }

    public void record(long owner, UUID key, String hash, long popupId) {
        jdbc.sql("INSERT INTO popup_create_requests (owner_id, idempotency_key, request_hash, popup_id) VALUES (?, ?, ?, ?)")
                .param(owner).param(key.toString()).param(hash).param(popupId).update();
    }

    private static java.math.BigDecimal epoch(java.time.Instant value) {
        return java.math.BigDecimal.valueOf(value.getEpochSecond()).add(java.math.BigDecimal.valueOf(value.getNano(), 9));
    }

    public record Replay(long popupId, String hash) {}
}
