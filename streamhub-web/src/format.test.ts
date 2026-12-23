import { expect, test } from 'vitest';
import { formatAgo, formatCount, formatDuration } from './format';

test('counts switch to 万 and never round up', () => {
  expect([0, 9999, 10_000, 12_999, 1_239_999].map(formatCount)).toEqual(['0', '9999', '1万', '1.2万', '123万']);
});

test('durations', () => {
  expect([5, 65, 3661].map(formatDuration)).toEqual(['0:05', '1:05', '1:01:01']);
});

test('relative time; a server clock slightly ahead still reads 刚刚', () => {
  const now = Date.parse('2026-12-22T12:00:00Z');
  expect(formatAgo('2026-12-22T12:00:03Z', now)).toBe('刚刚');
  expect(formatAgo('2026-12-22T11:15:00Z', now)).toBe('45 分钟前');
  expect(formatAgo('2026-12-20T11:00:00Z', now)).toBe('2 天前');
});
