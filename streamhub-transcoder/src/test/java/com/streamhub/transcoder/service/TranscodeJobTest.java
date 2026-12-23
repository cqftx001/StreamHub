package com.streamhub.transcoder.service;

import com.streamhub.common.event.VideoUploaded;
import com.streamhub.transcoder.mapper.TranscodeMapper;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TranscodeJobTest {
    private final TranscodeMapper mapper = mock(TranscodeMapper.class);
    private final PublicationService publications = mock(PublicationService.class);
    private final MediaProcessor processor = mock(MediaProcessor.class);
    private final TranscodeJob job = new TranscodeJob(mapper, publications, processor);
    private final VideoUploaded event = VideoUploaded.of(51, 42, "input", Instant.EPOCH);

    @Test
    void databaseUnavailableBeforeClaimDefersWithoutEncoding() {
        when(mapper.claim(eq(event), anyString())).thenThrow(new CannotCreateTransactionException("offline"));
        assertThatCode(() -> job.run(event)).doesNotThrowAnyException();
        verify(mapper, never()).fail(event);
        verify(mapper, never()).release(eq(51L), anyString());
        verifyNoInteractions(processor, publications);
    }

    @Test
    void failedReadAndFailedReleaseCanRecoverAfterLeaseExpiry() {
        when(mapper.claim(eq(event), anyString())).thenReturn(1);
        when(mapper.source(51)).thenThrow(new DataAccessResourceFailureException("offline"));
        doThrow(new DataAccessResourceFailureException("still offline")).when(mapper).release(eq(51L), anyString());
        assertThatCode(() -> job.run(event)).doesNotThrowAnyException();
        verify(mapper).release(eq(51L), anyString());
        verify(mapper, never()).fail(event);
        verifyNoInteractions(processor, publications);
    }
}
