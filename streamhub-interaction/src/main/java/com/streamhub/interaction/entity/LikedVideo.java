package com.streamhub.interaction.entity;

import java.time.LocalDateTime;

/** One persisted active like of a user, read newest first. */
public record LikedVideo(long videoId, LocalDateTime likedAt) {
}
