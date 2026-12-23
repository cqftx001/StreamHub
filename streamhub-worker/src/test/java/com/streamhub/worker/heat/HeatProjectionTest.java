package com.streamhub.worker.heat;

import com.streamhub.common.port.VideoCounterQuery;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class HeatProjectionTest {
    private final HeatMapper mapper = mock(HeatMapper.class);
    private final HotScores ranking = mock(HotScores.class);
    private final VideoCounterQuery counters = mock(VideoCounterQuery.class);
    private final HeatProjection projection = new HeatProjection(mapper, ranking, counters);

    @Test
    void failedCounterReadLeavesRankingIntactAndReleasesLock() {
        var ids = List.of(1L);
        when(mapper.lockRanking()).thenReturn(1);
        when(ranking.candidates(any())).thenReturn(ids);
        when(counters.findCounters(ids)).thenThrow(new IllegalStateException("counter read failed"));
        assertThatThrownBy(projection::rebuild).hasMessage("counter read failed");
        var order = inOrder(mapper, ranking, counters);
        order.verify(mapper).lockRanking();
        order.verify(ranking).candidates(any());
        order.verify(counters).findCounters(ids);
        order.verify(mapper).unlockRanking();
        order.verifyNoMoreInteractions();
    }

    @Test
    void busyRankingRejectsTheUpdateBeforeReadingOrWriting() {
        when(mapper.lockRanking()).thenReturn(0);
        assertThatThrownBy(() -> projection.refresh(List.of(1L))).hasMessage("Heat ranking busy");
        verifyNoInteractions(ranking, counters);
    }
}
