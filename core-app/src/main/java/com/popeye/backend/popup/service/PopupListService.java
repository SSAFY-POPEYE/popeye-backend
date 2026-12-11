package com.popeye.backend.popup.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.popeye.backend.popup.dto.PopupPageResponse;
import com.popeye.backend.popup.dto.PopupSummaryResponse;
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
    public PopupPageResponse findPage(int page, int size) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long totalPages = Math.ceilDiv(popupRepository.countVisible(now), size);
        if (page >= totalPages) {
            return new PopupPageResponse(List.of(), page, size, totalPages);
        }

        long offset = (long) page * size;
        List<PopupSummaryResponse> content = popupRepository.findVisible(now, size, offset).stream()
                .map(row -> new PopupSummaryResponse(row.popupId(), row.name(), row.place(), row.startDate(),
                        row.endsAt().minus(1, ChronoUnit.MICROS).atZone(SEOUL).toLocalDate(),
                        row.status(), row.openAt().atZone(SEOUL).toOffsetDateTime()))
                .toList();
        return new PopupPageResponse(content, page, size, totalPages);
    }
}
