package com.streamhub.feed.vo;

import java.util.List;

/** Same video cards as the following feed. Recommendations advance by daily exposure, without a cursor. */
public record RecommendationPage(List<FollowingFeedPage.Item> items) {
}
