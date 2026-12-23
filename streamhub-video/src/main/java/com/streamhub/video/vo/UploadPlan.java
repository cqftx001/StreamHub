package com.streamhub.video.vo;

import java.util.List;

public record UploadPlan(String videoId, boolean instant, String uploadId, long partSize, List<String> partUrls) {
}
