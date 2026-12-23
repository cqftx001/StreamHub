package com.streamhub.user.service.impl;

import com.streamhub.common.api.CursorPage;
import com.streamhub.common.port.FanoutMode;
import com.streamhub.common.port.FollowQuery;
import com.streamhub.user.error.UserErrorCode;
import com.streamhub.user.error.UserException;
import com.streamhub.user.mapper.FollowMapper;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;

@Service
public class FollowQueryImpl implements FollowQuery {
    private final FollowMapper mapper;

    public FollowQueryImpl(FollowMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public CursorPage<Long> followers(long authorId, Long cursor, int size) {
        return page(mapper.followers(authorId, after(cursor, size), size + 1), size);
    }

    @Override
    public CursorPage<Long> followees(long userId, Long cursor, int size) {
        return page(mapper.followees(userId, after(cursor, size), size + 1), size);
    }

    private static long after(Long cursor, int size) {
        if (size < 1 || size > 1000 || (cursor != null && cursor < 0)) {
            throw new UserException(UserErrorCode.INVALID_PAGE);
        }
        return cursor == null ? 0 : cursor;
    }

    private static CursorPage<Long> page(List<Long> ids, int size) {
        return ids.size() <= size ? CursorPage.last(ids)
                : new CursorPage<>(ids.subList(0, size), ids.get(size - 1));
    }

    @Override
    public boolean isFollowing(long followerId, long followeeId) {
        return mapper.isFollowing(followerId, followeeId);
    }

    @Override
    public Set<Long> followingAmong(long userId, Collection<Long> authorIds) {
        return authorIds.isEmpty() ? Set.of() : mapper.followingAmong(userId, authorIds);
    }

    @Override
    public FanoutMode fanoutMode(long authorId) {
        return Objects.requireNonNullElse(mapper.fanoutMode(authorId), FanoutMode.PUSH);
    }
}
