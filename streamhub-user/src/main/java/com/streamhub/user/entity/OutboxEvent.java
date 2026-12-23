package com.streamhub.user.entity;

import com.streamhub.common.event.CreatorUpgradeRequested;
import com.streamhub.common.event.DomainEvent;
import com.streamhub.common.event.UserFollowed;
import com.streamhub.common.event.UserUnfollowed;
import tools.jackson.databind.json.JsonMapper;

public record OutboxEvent(long id, String topic, String eventType, String payload) {
    public DomainEvent decode(JsonMapper json) {
        return switch (eventType) {
            case "UserFollowed" -> json.readValue(payload, UserFollowed.class);
            case "UserUnfollowed" -> json.readValue(payload, UserUnfollowed.class);
            case "CreatorUpgradeRequested" -> json.readValue(payload, CreatorUpgradeRequested.class);
            default -> throw new IllegalStateException("Unknown user event type: " + eventType);
        };
    }
}
