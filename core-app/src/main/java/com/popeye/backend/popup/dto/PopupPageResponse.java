package com.popeye.backend.popup.dto;

import java.util.List;

public record PopupPageResponse(List<PopupSummaryResponse> content, int page, int size, long totalPages) {}
