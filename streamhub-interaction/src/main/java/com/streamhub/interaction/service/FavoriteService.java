package com.streamhub.interaction.service;

import com.streamhub.interaction.mapper.CounterMapper;
import com.streamhub.interaction.mapper.FavoriteMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Favorites are idempotent: the primary key (user, video) admits one row, and the count moves only by the
 * rows actually inserted or deleted, so repeats and concurrent duplicates change nothing.
 */
@Service
public class FavoriteService {
    private final FavoriteMapper favorites;
    private final CounterMapper counters;
    private final VideoGuard videos;
    private final CountChanges changes;

    public FavoriteService(FavoriteMapper favorites, CounterMapper counters, VideoGuard videos,
                           CountChanges changes) {
        this.favorites = favorites;
        this.counters = counters;
        this.videos = videos;
        this.changes = changes;
    }

    @Transactional
    public void favorite(long video, long user) {
        videos.checkPublished(video);
        if (favorites.add(user, video) == 1) {
            counters.addFavorites(video, 1);
            changes.changed(video);
        }
    }

    /** Works on deleted videos too, so users can clean up their list. */
    @Transactional
    public void unfavorite(long video, long user) {
        if (favorites.remove(user, video) == 1) {
            counters.addFavorites(video, -1);
            changes.changed(video);
        }
    }

}
