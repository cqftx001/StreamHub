// @vitest-environment jsdom
// Race-prone user action sequences, driven through the real components.
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { ApiError } from '../api/client';
import * as api from '../api/endpoints';
import type { Comment } from '../api/types';
import { CommentsPanel } from '../components/CommentsPanel';
import { HomeFeedProvider } from '../state/homeFeed';
import { RelationsProvider } from '../state/relations';
import { HomePage } from './HomePage';
import { UploadPage } from './UploadPage';

const me = { userId: '1', nickname: '我', bio: '', avatarUrl: null, followerCount: 0, followingCount: 0 };
vi.mock('../state/session', () => ({ useMe: () => me }));

const comment = (id: string, rootId: string | null = null): Comment => ({
  id, videoId: '9', userId: '1', rootId, parentId: rootId, replyToUserId: null, content: `内容${id}`,
  createdAt: '2026-12-22T00:00:00Z', replyCount: null, replies: null,
});
const button = (name: string | RegExp) => screen.getByRole('button', { name });
const say = async (text: string) => {
  fireEvent.change(screen.getByLabelText('评论内容'), { target: { value: text } });
  fireEvent.click(button('发送'));
};

/** A response the test releases by hand, to make answers arrive out of order. */
const held = <T,>() => {
  let release!: (value: T) => void;
  const promise = new Promise<T>((resolve) => { release = resolve; });
  return { promise, release: (value: T) => act(async () => release(value)) };
};
const renderComments = () => render(
  <MemoryRouter><RelationsProvider><CommentsPanel videoId="9" /></RelationsProvider></MemoryRouter>);
const shown = (pattern: RegExp) => screen.queryAllByText(pattern).map((node) => node.textContent);

/** Scrolls the newest paged list to its end. */
let reachEnd: (entries: { isIntersecting: boolean }[]) => void;

beforeEach(() => {
  vi.stubGlobal('IntersectionObserver', class {
    constructor(callback: typeof reachEnd) { reachEnd = callback; }
    observe() {}
    disconnect() {}
  });
  vi.spyOn(HTMLMediaElement.prototype, 'play').mockResolvedValue();
  vi.spyOn(HTMLMediaElement.prototype, 'pause').mockReturnValue();
  vi.spyOn(api.users, 'get').mockResolvedValue(me);
  vi.spyOn(api.users, 'followings').mockResolvedValue({ items: [], nextCursor: null });
  vi.spyOn(api.users, 'likes').mockResolvedValue({ items: [], nextCursor: null });
});
afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  sessionStorage.clear();
});

test('replying before expanding does not skip the replies in between', async () => {
  const stored = ['11', '12', '13', '14', '15'].map((id) => comment(id, '10'));
  vi.spyOn(api.comments, 'list').mockResolvedValue({
    items: [{ ...comment('10'), replyCount: 5, replies: stored.slice(0, 3) }], nextCursor: null,
  });
  vi.spyOn(api.comments, 'create').mockImplementation(async () => {
    stored.push(comment('16', '10'));
    return stored.at(-1)!;
  });
  // Like the backend: replies after the cursor, oldest first, here one per page.
  vi.spyOn(api.comments, 'replies').mockImplementation(async (_root, cursor) => {
    const rest = stored.filter((reply) => Number(reply.id) > Number(cursor ?? 0));
    return { items: rest.slice(0, 1), nextCursor: rest.length > 1 ? rest[0].id : null };
  });
  renderComments();
  await screen.findByText('内容10');
  fireEvent.click(screen.getAllByRole('button', { name: '回复' })[0]);
  await say('第六条');
  await screen.findByText('内容16');

  for (const id of ['14', '15']) {
    fireEvent.click(button(/展开/));
    await screen.findByText(`内容${id}`);
  }
  expect(shown(/^内容1[1-6]$/)).toEqual(['内容11', '内容12', '内容13', '内容14', '内容15', '内容16']);
});

/** A thread (10) with six replies (11 to 16), of which the list shows three. */
function sixReplies() {
  const stored = ['11', '12', '13', '14', '15', '16'].map((id) => comment(id, '10'));
  vi.spyOn(api.comments, 'list').mockResolvedValue({
    items: [{ ...comment('10'), replyCount: 6, replies: stored.slice(0, 3) }], nextCursor: null,
  });
  return stored;
}

test('a reply already listed by the expanded page is not added again by its own late response', async () => {
  const stored = sixReplies();
  const created = held<Comment>();
  vi.spyOn(api.comments, 'create').mockReturnValue(created.promise);
  vi.spyOn(api.comments, 'replies').mockResolvedValue({
    items: [...stored.slice(3), comment('17', '10')], nextCursor: null,
  });
  renderComments();
  await screen.findByText('内容10');
  fireEvent.click(screen.getAllByRole('button', { name: '回复' })[0]);
  await say('第七条');
  fireEvent.click(button(/展开/));
  await screen.findByText('内容17');
  await created.release(comment('17', '10'));
  expect(shown(/^内容17$/)).toHaveLength(1);
  expect(screen.queryByRole('button', { name: /展开/ })).toBeNull();
});

test('a page requested before a reply was deleted does not bring it back', async () => {
  const stored = sixReplies();
  const page = held<{ items: Comment[]; nextCursor: null }>();
  vi.spyOn(api.comments, 'create').mockResolvedValue(comment('17', '10'));
  vi.spyOn(api.comments, 'replies').mockReturnValue(page.promise);
  vi.spyOn(api.comments, 'remove').mockResolvedValue(null);
  renderComments();
  await screen.findByText('内容10');
  fireEvent.click(screen.getAllByRole('button', { name: '回复' })[0]);
  await say('第七条');
  await screen.findByText('内容17');
  fireEvent.click(button(/展开/));
  fireEvent.click(screen.getAllByRole('button', { name: '删除' }).at(-1)!);
  await waitFor(() => expect(shown(/^内容17$/)).toEqual([]));
  await page.release({ items: [...stored.slice(3), comment('17', '10')], nextCursor: null });
  expect(shown(/^内容1[1-7]$/)).toEqual(['内容11', '内容12', '内容13', '内容14', '内容15', '内容16']);
  expect(screen.queryByRole('button', { name: /展开/ })).toBeNull();
});

test('top-level comments survive the same two races', async () => {
  const list = held<{ items: Comment[]; nextCursor: string }>();
  const next = held<{ items: Comment[]; nextCursor: null }>();
  const created = held<Comment>();
  const top = (id: string) => ({ ...comment(id), replyCount: 0, replies: [] });
  vi.spyOn(api.comments, 'list').mockReturnValueOnce(list.promise).mockReturnValueOnce(next.promise);
  vi.spyOn(api.comments, 'create').mockReturnValue(created.promise);
  vi.spyOn(api.comments, 'remove').mockResolvedValue(null);
  renderComments();
  await say('新评论');
  await list.release({ items: [top('30'), top('20')], nextCursor: '20' });
  await created.release(comment('30'));
  expect(shown(/^内容\d+$/)).toEqual(['内容30', '内容20']);

  act(() => reachEnd([{ isIntersecting: true }]));
  fireEvent.click(screen.getAllByRole('button', { name: '删除' })[1]);
  await waitFor(() => expect(shown(/^内容20$/)).toEqual([]));
  await next.release({ items: [top('20'), top('10')], nextCursor: null });
  expect(shown(/^内容\d+$/)).toEqual(['内容30', '内容10']);
});

/** The home feed with four videos. Video 9 has `server.count` comments. */
async function openFeed(server: { count: number }) {
  const counts = (videoId: string) =>
    ({ likeCount: 0, commentCount: videoId === '9' ? server.count : 0, favoriteCount: 0 });
  vi.spyOn(api.feed, 'recommend').mockResolvedValueOnce({
    items: ['9', '8', '7', '6'].map((videoId) => ({ videoId, title: videoId, coverUrl: '/c', durationSeconds: 5 })),
    nextCursor: null,
  }).mockResolvedValue({ items: [], nextCursor: null });
  vi.spyOn(api.videos, 'stats').mockImplementation(async (videoId) => counts(videoId));
  vi.spyOn(api.videos, 'detail').mockImplementation(async (videoId) => ({
    videoId, authorId: '1', title: `视频${videoId}`, playbackUrl: '/v', coverUrl: '/c', durationSeconds: 5,
    publishedAt: '2026-12-22T00:00:00Z', ...counts(videoId),
  }));
  vi.spyOn(HTMLElement.prototype, 'clientHeight', 'get').mockReturnValue(100);
  const { container } = render(
    <MemoryRouter><RelationsProvider><HomeFeedProvider><HomePage /></HomeFeedProvider></RelationsProvider></MemoryRouter>);
  const feed = container.querySelector('.feed')!;
  await screen.findByText('视频9');
  const leave = async () => {
    fireEvent.scroll(feed, { target: { scrollTop: 200 } });
    await waitFor(() => expect(screen.queryByText('视频9')).toBeNull());
  };
  const comeBack = async () => {
    fireEvent.scroll(feed, { target: { scrollTop: 0 } });
    await screen.findByText('视频9');
  };
  return {
    count: () => container.querySelector('.slide [aria-label="评论"]')?.textContent,
    toggleComments: () => fireEvent.click(container.querySelector('.slide [aria-label="评论"]')!),
    leave, comeBack,
  };
}

test('the home feed counts a comment once after the player is mounted again', async () => {
  const server = { count: 1 };
  vi.spyOn(api.comments, 'list').mockResolvedValue({
    items: [{ ...comment('10'), replyCount: 0, replies: [] }], nextCursor: null,
  });
  vi.spyOn(api.comments, 'create').mockImplementation(async () => { server.count++; return comment('20'); });
  vi.spyOn(api.comments, 'remove').mockImplementation(async () => { server.count--; return null; });
  const feed = await openFeed(server);
  feed.toggleComments();
  await screen.findByText('内容10');
  await say('新评论');
  await waitFor(() => expect(feed.count()).toBe('2'));
  await feed.leave();
  await feed.comeBack();
  expect(feed.count()).toBe('2');

  await screen.findByText('内容10');
  fireEvent.click(screen.getAllByRole('button', { name: '删除' })[0]);
  await waitFor(() => expect(feed.count()).toBe('1'));
  await feed.leave();
  await feed.comeBack();
  expect(feed.count()).toBe('1');
});

test('a comment response arriving after the player was mounted again is not counted twice', async () => {
  const server = { count: 0 };
  const created = held<Comment>();
  vi.spyOn(api.comments, 'list').mockResolvedValue({ items: [], nextCursor: null });
  vi.spyOn(api.comments, 'create').mockImplementation(() => { server.count++; return created.promise; });
  const feed = await openFeed(server);
  feed.toggleComments();
  await screen.findByText(/还没有评论/);
  await say('新评论');
  feed.toggleComments();
  await feed.leave();
  await feed.comeBack();
  expect(feed.count()).toBe('1');
  await created.release(comment('20'));
  expect(feed.count()).toBe('1');
});

test('a comment stored after the player was mounted again is still counted', async () => {
  const server = { count: 0 };
  const created = held<Comment>();
  vi.spyOn(api.comments, 'list').mockResolvedValue({ items: [], nextCursor: null });
  vi.spyOn(api.comments, 'create').mockReturnValue(created.promise);
  const feed = await openFeed(server);
  feed.toggleComments();
  await screen.findByText(/还没有评论/);
  await say('新评论');
  feed.toggleComments();
  await feed.leave();
  await feed.comeBack();
  expect(feed.count()).toBe('0');
  server.count++;
  await created.release(comment('20'));
  await waitFor(() => expect(feed.count()).toBe('1'));
});

test('a late delete response does not lower the count twice', async () => {
  // More than one, so that a second decrement would not be hidden by a floor at zero.
  const server = { count: 5 };
  const removed = held<null>();
  vi.spyOn(api.comments, 'list').mockResolvedValue({
    items: [{ ...comment('10'), replyCount: 0, replies: [] }], nextCursor: null,
  });
  vi.spyOn(api.comments, 'remove').mockImplementation(() => { server.count--; return removed.promise; });
  const feed = await openFeed(server);
  feed.toggleComments();
  await screen.findByText('内容10');
  fireEvent.click(button('删除'));
  feed.toggleComments();
  await feed.leave();
  await feed.comeBack();
  expect(feed.count()).toBe('4');
  await removed.release(null);
  expect(feed.count()).toBe('4');
});

async function uploadAndPoll() {
  vi.stubGlobal('URL', Object.assign(URL, { createObjectURL: () => 'blob:x', revokeObjectURL: () => {} }));
  vi.spyOn(api.uploads, 'init').mockResolvedValue({ videoId: '9', instant: true, uploadId: null, partSize: 0, partUrls: [] });
  vi.useFakeTimers({ shouldAdvanceTime: true });
  const { container } = render(<MemoryRouter><UploadPage /></MemoryRouter>);
  const file = new File(['x'], 'a.mp4', { type: 'video/mp4' });
  // jsdom's File has no arrayBuffer on slices.
  file.slice = () => ({ arrayBuffer: async () => new ArrayBuffer(1) }) as Blob;
  fireEvent.change(container.querySelector('input[type=file]')!, { target: { files: [file] } });
  fireEvent.click(button('发布'));
  await screen.findByText('正在转码');
}

test('polling stops when the video was deleted, and offers a new upload', async () => {
  const status = vi.spyOn(api.videos, 'status').mockRejectedValue(new ApiError(404, 'VIDEO_1001', 'Video not found'));
  await uploadAndPoll();
  await act(() => vi.advanceTimersByTimeAsync(60_000));
  expect(screen.queryByText('作品已删除')).not.toBeNull();
  expect(status).toHaveBeenCalledOnce();
  fireEvent.click(button('再传一个'));
  expect(screen.queryByText('上传视频')).not.toBeNull();
});

test('a short outage does not end polling', async () => {
  const down = new ApiError(503, 'UNKNOWN', 'down');
  const status = vi.spyOn(api.videos, 'status');
  for (let i = 0; i < 5; i++) status.mockRejectedValueOnce(down);
  status.mockResolvedValue({ videoId: '9', status: 'PUBLISHED' });
  await uploadAndPoll();
  await act(() => vi.advanceTimersByTimeAsync(60_000));
  expect(screen.queryByText('已发布')).not.toBeNull();
});

test('a lasting outage is reported and can be checked again', async () => {
  const status = vi.spyOn(api.videos, 'status').mockRejectedValue(new ApiError(0, 'NETWORK', 'down'));
  await uploadAndPoll();
  await act(() => vi.advanceTimersByTimeAsync(60_000));
  expect(screen.queryByText('查不到转码状态')).not.toBeNull();
  expect(status).toHaveBeenCalledTimes(6);
  status.mockResolvedValue({ videoId: '9', status: 'PUBLISHED' });
  fireEvent.click(button('再查一次'));
  await act(() => vi.advanceTimersByTimeAsync(5000));
  expect(screen.queryByText('已发布')).not.toBeNull();
});
