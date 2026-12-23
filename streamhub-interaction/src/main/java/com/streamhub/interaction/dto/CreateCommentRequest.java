package com.streamhub.interaction.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * @param parentId the comment being answered; absent for a top-level comment. Ids travel as strings
 *                 in JSON, which Jackson coerces.
 */
public record CreateCommentRequest(@NotBlank @Size(max = 500) String content, Long parentId) {
}
