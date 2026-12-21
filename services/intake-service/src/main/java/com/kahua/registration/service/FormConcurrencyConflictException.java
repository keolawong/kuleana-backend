package com.kahua.registration.service;

import java.time.OffsetDateTime;

public class FormConcurrencyConflictException extends RuntimeException {

    private final OffsetDateTime currentUpdatedAtUtc;

    public FormConcurrencyConflictException(String message, OffsetDateTime currentUpdatedAtUtc) {
        super(message);
        this.currentUpdatedAtUtc = currentUpdatedAtUtc;
    }

    public OffsetDateTime getCurrentUpdatedAtUtc() {
        return currentUpdatedAtUtc;
    }
}
