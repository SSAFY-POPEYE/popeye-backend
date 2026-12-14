package com.popeye.backend.popup.dto;

import java.util.List;

public record PopupTimeSlotsResponse(String code, Data data) {

    public record Data(String popupId, int maxCompanions, List<TimeSlot> timeSlots, String observedAt) {}

    public record TimeSlot(String slotId, String startsAt, String endsAt, int remainingCapacity, Status status) {}

    public enum Status { AVAILABLE, SOLD_OUT }
}
