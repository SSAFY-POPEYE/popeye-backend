package com.popeye.backend.popup.service;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import com.popeye.backend.popup.dto.PopupCreateRequest;
import com.popeye.backend.popup.dto.PopupValidationError.FieldError;
import com.popeye.backend.popup.repository.PopupCreateRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class PopupCreateService {
    private static final JsonMapper JSON = new JsonMapper();
    private final PopupCreateRepository repository;
    private final Clock clock;

    public PopupCreateService(PopupCreateRepository repository, @Qualifier("applicationClock") Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Outcome create(long owner, UUID key, PopupCreateRequest request) {
        // A persistent member row serializes absent keys too, across all app instances.
        // This deliberately also serializes different creation keys belonging to the same member.
        if (!repository.lockOwner(owner)) throw new UnknownOwner();
        String hash = fingerprint(request);
        var replay = repository.findReplay(owner, key);
        if (replay.isPresent()) {
            if (!replay.get().hash().equals(hash)) throw new Conflict();
            return new Outcome(replay.get().popupId(), false);
        }
        // Successful retries remain valid after opening/end times have passed.
        if (!request.bookingOpensAt().isAfter(clock.instant()))
            throw new PopupCreateValidation.Invalid(List.of(new FieldError("bookingOpensAt", "예약 오픈은 현재보다 미래여야 해요.")));
        long popup = repository.insert(owner, request);
        repository.record(owner, key, hash, popup);
        return new Outcome(popup, true);
    }

    private static String fingerprint(PopupCreateRequest request) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(request)));
        } catch (NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }

    public record Outcome(long popupId, boolean created) {}
    public static final class Conflict extends RuntimeException {}
    public static final class UnknownOwner extends RuntimeException {}
}
