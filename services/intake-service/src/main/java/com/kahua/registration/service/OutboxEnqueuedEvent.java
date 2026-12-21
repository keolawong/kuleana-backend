package com.kahua.registration.service;

import java.util.UUID;

public record OutboxEnqueuedEvent(UUID outboxId) {
}
