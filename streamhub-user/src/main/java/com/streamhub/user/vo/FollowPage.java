package com.streamhub.user.vo;

import com.streamhub.common.api.CursorPage;

import java.util.List;

/** Keep snowflake ids and cursors lossless for JavaScript clients. */
public record FollowPage(List<String> items, String nextCursor) {
    public static FollowPage from(CursorPage<Long> page) {
        return new FollowPage(page.items().stream().map(String::valueOf).toList(),
                page.hasMore() ? page.nextCursor().toString() : null);
    }
}
