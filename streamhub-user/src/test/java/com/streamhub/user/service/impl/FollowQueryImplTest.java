package com.streamhub.user.service.impl;

import com.streamhub.common.port.FanoutMode;
import com.streamhub.user.error.UserException;
import com.streamhub.user.mapper.FollowMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FollowQueryImplTest {
    private final FollowMapper mapper = mock(FollowMapper.class);
    private final FollowQueryImpl query = new FollowQueryImpl(mapper);

    @Test
    void usesLastReturnedIdAsExclusiveCursorOnlyWhenAnotherRowExists() {
        when(mapper.followers(1, 0, 3)).thenReturn(List.of(2L, 5L, 8L));
        when(mapper.followers(1, 5, 3)).thenReturn(List.of(8L, 10L));
        var first = query.followers(1, null, 2);
        assertThat(first.items()).containsExactly(2L, 5L);
        assertThat(first.nextCursor()).isEqualTo(5L);
        var last = query.followers(1, first.nextCursor(), 2);
        assertThat(last.items()).containsExactly(8L, 10L);
        assertThat(last.hasMore()).isFalse();
    }

    @Test
    void rejectsInvalidBoundsAndAvoidsEmptyInClause() {
        assertThatThrownBy(() -> query.followers(1, -1L, 1)).isInstanceOf(UserException.class);
        assertThatThrownBy(() -> query.followees(1, null, 0)).isInstanceOf(UserException.class);
        assertThatThrownBy(() -> query.followees(1, null, Integer.MAX_VALUE)).isInstanceOf(UserException.class);
        assertThat(query.followingAmong(1, List.of())).isEmpty();
        verifyNoInteractions(mapper);
    }

    @Test
    void missingAuthorDefaultsToPush() {
        assertThat(query.fanoutMode(1)).isEqualTo(FanoutMode.PUSH);
    }
}
