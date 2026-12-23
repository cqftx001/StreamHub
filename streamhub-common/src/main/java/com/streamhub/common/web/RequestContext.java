package com.streamhub.common.web;

import org.slf4j.MDC;

/**
 * Access to the id of the request being handled on this thread.
 *
 * <p>{@link RequestIdFilter} puts the id into the SLF4J MDC, so it appears in every log line
 * and in every {@code ResponseResult}.</p>
 */
public final class RequestContext {

    public static final String REQUEST_ID_KEY = "requestId";
    public static final String REQUEST_ID_HEADER = "X-Request-Id";

    private RequestContext() {
    }

    /** Returns the current request id, or {@code null} outside a request (e.g. in a Kafka consumer). */
    public static String currentRequestId() {
        return MDC.get(REQUEST_ID_KEY);
    }
}
