package com.streamhub.worker.heat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class HeatWorkerTest {
    private static final int PAGE = HeatWorker.SCAN_PAGE;
    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 21, 8, 0);
    private final HeatMapper mapper = mock(HeatMapper.class);
    private final HeatProjection projection = mock(HeatProjection.class);
    private final HeatWorker worker = new HeatWorker(mapper, projection);

    @BeforeEach
    void tablesExist() {
        when(mapper.ready()).thenReturn(true);
        when(mapper.countScanReady()).thenReturn(true);
    }

    private static List<HeatMapper.CountChange> rows(long from, long to, LocalDateTime at) {
        return LongStream.rangeClosed(from, to).mapToObj(id -> new HeatMapper.CountChange(id, at)).toList();
    }

    private static List<Long> ids(List<HeatMapper.CountChange> rows) {
        return rows.stream().map(HeatMapper.CountChange::videoId).toList();
    }

    @Test
    void oneScanWalksThePendingRowsOnceInVideoIdOrderUpToItsStartingBound() {
        var first = rows(1, PAGE, AT);
        var second = rows(PAGE + 1, PAGE + 1, AT);
        when(mapper.maxPendingVideo()).thenReturn(PAGE + 1L);
        when(mapper.pendingCounts(0, PAGE + 1L, PAGE)).thenReturn(first);
        when(mapper.pendingCounts(PAGE, PAGE + 1L, PAGE)).thenReturn(second);

        worker.scanCountChanges();

        var order = inOrder(mapper, projection);
        order.verify(mapper).maxPendingVideo();
        order.verify(mapper).pendingCounts(0, PAGE + 1L, PAGE);
        order.verify(projection).refresh(ids(first));
        order.verify(mapper).markRefreshed(first);
        order.verify(mapper).pendingCounts(PAGE, PAGE + 1L, PAGE);
        order.verify(projection).refresh(List.of(PAGE + 1L));
        order.verify(mapper).markRefreshed(second);
        order.verifyNoMoreInteractions();
    }

    @Test
    void rowsAddedOrRestampedDuringAScanWaitForTheNextOne() {
        // The scan starts with exactly one full page pending: ids 1..1000.
        var first = rows(1, PAGE, AT);
        when(mapper.maxPendingVideo()).thenReturn((long) PAGE);
        when(mapper.pendingCounts(0, PAGE, PAGE)).thenReturn(first);
        // While that page is being written, video 1 gets another comment and video 5000 its first one.
        LocalDateTime later = AT.plusSeconds(3);
        var next = List.of(new HeatMapper.CountChange(1, later), new HeatMapper.CountChange(5000, later));
        doAnswer(call -> {
            when(mapper.maxPendingVideo()).thenReturn(5000L);
            when(mapper.pendingCounts(0, 5000L, PAGE)).thenReturn(next);
            return null;
        }).when(projection).refresh(ids(first));
        // Within the starting bound nothing is left after the first page.
        when(mapper.pendingCounts(PAGE, PAGE, PAGE)).thenReturn(List.of());

        worker.scanCountChanges();

        // The scan stopped at the bound it started with, not at the new largest id.
        verify(mapper).pendingCounts(PAGE, PAGE, PAGE);
        verify(mapper, never()).pendingCounts(PAGE, 5000L, PAGE);
        verify(projection, never()).refresh(List.of(1L, 5000L));

        // The next scan picks up both the new video and the restamped one.
        worker.scanCountChanges();
        verify(projection).refresh(List.of(1L, 5000L));
        verify(mapper).markRefreshed(next);
    }

    @Test
    void nothingPendingSkipsTheScan() {
        when(mapper.maxPendingVideo()).thenReturn(null);
        worker.scanCountChanges();
        verify(mapper, never()).pendingCounts(anyLong(), anyLong(), anyInt());
        verifyNoInteractions(projection);
    }

    @Test
    void failedRefreshLeavesTheStampsPending() {
        var page = rows(5, 6, AT);
        when(mapper.maxPendingVideo()).thenReturn(6L);
        when(mapper.pendingCounts(anyLong(), anyLong(), anyInt())).thenReturn(page);
        doThrow(new IllegalStateException("Heat ranking busy")).when(projection).refresh(List.of(5L, 6L));

        assertThatThrownBy(worker::scanCountChanges).hasMessage("Heat ranking busy");
        verify(mapper, never()).markRefreshed(page);
    }
}
