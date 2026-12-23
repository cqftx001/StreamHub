import { request, requestAnonymous } from './client';
import type {
  AccessToken, Comment, Id, Page, PublishStatus, UploadPlan, UserProfile, VideoCard, VideoCounts, VideoDetail,
} from './types';

function query(cursor: string | null, size: number): string {
  const params = new URLSearchParams({ size: String(size) });
  if (cursor) params.set('cursor', cursor);
  return `?${params}`;
}

/** Presigned URLs point at the storage server. Send them through the /storage proxy (vite.config.ts). */
export function viaProxy(presigned: string): string {
  const url = new URL(presigned);
  return `/storage${url.pathname}${url.search}`;
}

const withCover = <T extends { coverUrl: string }>(card: T): T => ({ ...card, coverUrl: viaProxy(card.coverUrl) });

async function cards(path: string, signal?: AbortSignal): Promise<Page<VideoCard>> {
  const page = await request<{ items: VideoCard[]; nextCursor?: string | null }>(path, { signal });
  return { items: page.items.map(withCover), nextCursor: page.nextCursor ?? null };
}

export const auth = {
  register: (email: string, password: string) => requestAnonymous<unknown>('/auth/register', { email, password }),
  login: (email: string, password: string) => requestAnonymous<AccessToken>('/auth/login', { email, password }),
  logout: () => request<null>('/auth/logout', { method: 'POST' }),
};

export const users = {
  me: () => request<UserProfile>('/users/me'),
  get: (id: Id) => request<UserProfile>(`/users/${id}`),
  update: (profile: { nickname: string; bio: string; avatarUrl: string | null }) =>
    request<UserProfile>('/users/me', { method: 'PUT', body: profile }),
  follow: (id: Id, on: boolean) => request<null>(`/users/${id}/follow`, { method: on ? 'POST' : 'DELETE' }),
  followers: (id: Id, cursor: string | null, size = 20) =>
    request<Page<Id>>(`/users/${id}/followers${query(cursor, size)}`),
  followings: (id: Id, cursor: string | null, size = 20) =>
    request<Page<Id>>(`/users/${id}/followings${query(cursor, size)}`),
  videos: (id: Id, cursor: string | null) => cards(`/users/${id}/videos${query(cursor, 20)}`),
  likes: (cursor: string | null, size = 20) => cards(`/users/me/likes${query(cursor, size)}`),
};

export const feed = {
  recommend: () => cards('/feed/recommend?size=10'),
  hot: () => cards('/rank/hot'),
  following: (cursor: string | null) => cards(`/feed/following${query(cursor, 12)}`),
};

export const videos = {
  detail: async (id: Id) => {
    const video = withCover(await request<VideoDetail>(`/videos/${id}`));
    return { ...video, playbackUrl: viaProxy(video.playbackUrl) };
  },
  stats: (id: Id) => request<VideoCounts>(`/videos/${id}/stats`),
  rename: (id: Id, title: string) => request<null>(`/videos/${id}`, { method: 'PUT', body: { title } }),
  remove: (id: Id) => request<null>(`/videos/${id}`, { method: 'DELETE' }),
  like: (id: Id, on: boolean) => request<null>(`/videos/${id}/like`, { method: on ? 'POST' : 'DELETE' }),
  favorite: (id: Id, on: boolean) => request<null>(`/videos/${id}/favorite`, { method: on ? 'POST' : 'DELETE' }),
  status: (id: Id, signal?: AbortSignal) =>
    request<{ videoId: Id; status: PublishStatus }>(`/videos/${id}/status`, { signal }),
};

export const comments = {
  list: (video: Id, cursor: string | null) =>
    request<Page<Comment>>(`/videos/${video}/comments${query(cursor, 20)}`),
  replies: (root: Id, cursor: string | null) =>
    request<Page<Comment>>(`/comments/${root}/replies${query(cursor, 20)}`),
  create: (video: Id, content: string, parentId: Id | null) =>
    request<Comment>(`/videos/${video}/comments`, { method: 'POST', body: { content, parentId } }),
  remove: (id: Id) => request<null>(`/comments/${id}`, { method: 'DELETE' }),
};

export const uploads = {
  init: (body: { md5: string; size: number; title: string }, signal: AbortSignal) =>
    request<UploadPlan>('/videos/upload/init', { method: 'POST', body, signal }),
  complete: (body: { videoId: Id; uploadId: string; parts: { partNumber: number; etag: string }[] },
             signal: AbortSignal) =>
    request<{ videoId: Id; status: PublishStatus }>('/videos/upload/complete', { method: 'POST', body, signal }),
};
