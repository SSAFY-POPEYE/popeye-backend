package com.popeye.backend.popup.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.popeye.backend.popup.dto.HostPopupListResponse;
import com.popeye.backend.popup.dto.HostPopupListResponse.Data;
import com.popeye.backend.popup.dto.HostPopupListResponse.Item;
import com.popeye.backend.popup.dto.HostPopupListResponse.Status;
import com.popeye.backend.popup.dto.HostPopupListResponse.Visibility;
import com.popeye.backend.popup.repository.PopupRepository;
import com.popeye.backend.popup.repository.PopupRepository.HostPopupRow;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HostPopupListService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final PopupRepository popupRepository;
    private final Clock clock;

    public HostPopupListService(PopupRepository popupRepository, @Qualifier("applicationClock") Clock clock) {
        this.popupRepository = popupRepository;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public HostPopupListResponse findPage(long memberId, int page, int size) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long totalElements = popupRepository.countOwned(memberId);
        long totalPages = Math.ceilDiv(totalElements, size);
        if (page >= totalPages) {
            return HostPopupListResponse.of(new Data(List.of(), page, size, totalElements, totalPages, false));
        }

        List<Item> items = popupRepository.findOwned(memberId, now, size, (long) page * size).stream()
                .map(row -> toItem(row, now))
                .toList();
        return HostPopupListResponse.of(new Data(items, page, size, totalElements, totalPages,
                (long) page + 1 < totalPages));
    }

    private Item toItem(HostPopupRow owned, Instant now) {
        var row = owned.popup();
        Status status = !now.isBefore(row.endsAt()) ? Status.ENDED
                : Status.valueOf(BookingStatusPolicy.of(row.opensAt(), row.hasAvailableSlot(), now).name());
        return new Item(Long.toString(row.popupId()), row.name(), row.location(), row.startDate(),
                row.endsAt().minus(1, ChronoUnit.MICROS).atZone(SEOUL).toLocalDate(),
                row.opensAt().atZone(SEOUL).toOffsetDateTime(), status, Visibility.valueOf(owned.visibility()));
    }
}
