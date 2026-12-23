package com.streamhub.user.service;

import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.UserFollowed;
import com.streamhub.common.messaging.EventPublisher;
import com.streamhub.user.entity.OutboxEvent;
import com.streamhub.user.mapper.OutboxMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class UserEventDispatcherTest {
    private final OutboxMapper mapper = mock(OutboxMapper.class);
    private final JsonMapper json = JsonMapper.builder().build();

    private void dispatch(EventPublisher publisher) {
        var event = UserFollowed.of(1, 2, Instant.EPOCH);
        var row = new OutboxEvent(7, KafkaTopics.USER_FOLLOW, "UserFollowed", json.writeValueAsString(event));
        when(mapper.due()).thenReturn(List.of(row));
        when(mapper.claim(7)).thenReturn(1);
        new UserEventDispatcher(mapper, publisher, json, Runnable::run, Runnable::run).wakeUp();
    }

    @Test
    void synchronousSendFailureSchedulesRetryWithoutLeaseError(CapturedOutput output) {
        dispatch((topic, event) -> { throw new IllegalStateException("send failed"); });
        verify(mapper).retry(7);
        verify(mapper, never()).acknowledge(7);
        assertThat(output.getAll()).contains("Will retry user event id=7").doesNotContain("lease will expire");
    }

    @Test
    void failedAcknowledgementLogsDatabaseErrorWithoutReschedulingSend(CapturedOutput output) {
        doThrow(new IllegalStateException("delete failed")).when(mapper).acknowledge(7);
        dispatch((topic, event) -> CompletableFuture.completedFuture(null));
        verify(mapper, never()).retry(7);
        assertThat(output.getAll()).contains("Outbox acknowledgement failed, lease will expire: id=7", "delete failed");
    }

    @Test
    void failedRetryUpdateReportsLeaseExpiry(CapturedOutput output) {
        doThrow(new IllegalStateException("update failed")).when(mapper).retry(7);
        dispatch((topic, event) -> CompletableFuture.failedFuture(new IllegalStateException("send failed")));
        verify(mapper).retry(7);
        assertThat(output.getAll()).contains("Outbox retry update failed, lease will expire: id=7", "update failed")
                .doesNotContain("Will retry user event");
    }
}
