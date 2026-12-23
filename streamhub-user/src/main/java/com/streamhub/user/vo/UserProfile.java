package com.streamhub.user.vo;

public record UserProfile(String userId, String nickname, String bio, String avatarUrl,
                          long followerCount, long followingCount) {
}
