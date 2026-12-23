package com.streamhub.common.api;

import java.util.List;

/**
 * One page of a cursor-paginated list. Pass {@code nextCursor} back to get the next page; it is
 * {@code null} when there are no more items.
 */
public record CursorPage<T>(List<T> items, Long nextCursor) {

    public CursorPage {
        items = List.copyOf(items);
    }

    public static <T> CursorPage<T> last(List<T> items) {
        return new CursorPage<>(items, null);
    }

    public boolean hasMore() {
        return nextCursor != null;
    }
}
