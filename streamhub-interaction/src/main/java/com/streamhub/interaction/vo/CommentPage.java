package com.streamhub.interaction.vo;

import java.util.List;

/** {@code nextCursor} is {@code null} on the last page. */
public record CommentPage(List<CommentView> items, String nextCursor) {
}
