package com.popeye.backend.popup.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.popeye.backend.popup.dto.PopupListResponse;
import com.popeye.backend.popup.dto.PopupListResponse.Data;
import com.popeye.backend.popup.dto.PopupListResponse.Item;
import com.popeye.backend.popup.repository.PopupRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PopupListService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final PopupRepository popupRepository;
    private final Clock clock;

    public PopupListService(PopupRepository popupRepository, @Qualifier("applicationClock") Clock clock) {
        this.popupRepository = popupRepository;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PopupListResponse findPage(int page, int size) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long totalElements = popupRepository.countVisible(now);
        long totalPages = Math.ceilDiv(totalElements, size);
        if (page >= totalPages) {
            return PopupListResponse.of(new Data(List.of(), page, size, totalElements, totalPages, false));
        }

        long offset = (long) page * size;
        List<Item> items = popupRepository.findVisible(now, size, offset).stream()
                .map(row -> new Item(Long.toString(row.popupId()), row.name(), row.location(), row.startDate(),
                        row.endsAt().minus(1, ChronoUnit.MICROS).atZone(SEOUL).toLocalDate(),
                        row.opensAt().atZone(SEOUL).toOffsetDateTime(),
                        BookingStatusPolicy.of(row.opensAt(), row.hasAvailableSlot(), now)))
                .toList();
        boolean hasNext = (long) page + 1 < totalPages;
        return PopupListResponse.of(new Data(items, page, size, totalElements, totalPages, hasNext));
    }
}
