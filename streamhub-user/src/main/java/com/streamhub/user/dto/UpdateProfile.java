package com.streamhub.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record UpdateProfile(
        @NotBlank @Size(max = 40) String nickname,
        @Size(max = 200) String bio,
        @Size(max = 512) @Pattern(regexp = "https?://[^\\s]+") String avatarUrl) {
}
