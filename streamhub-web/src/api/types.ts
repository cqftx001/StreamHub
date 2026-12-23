/** Ids are 64-bit snowflakes, so the backend sends them as strings. Never convert them to numbers. */
export type Id = string;

export interface ApiEnvelope<T> {
  code: string;
  message: string;
  data: T;
  requestId: string | null;
}

export interface Page<T> {
  items: T[];
  nextCursor: string | null;
}

export interface AccessToken {
  tokenType: string;
  accessToken: string;
  expiresIn: number;
}

export interface UserProfile {
  userId: Id;
  nickname: string;
  bio: string;
  avatarUrl: string | null;
  followerCount: number;
  followingCount: number;
}

/** What every list returns. Author works omit authorId; the liked list has likedAt instead of publishedAt. */
export interface VideoCard {
  videoId: Id;
  authorId?: Id;
  title: string;
  coverUrl: string;
  durationSeconds: number;
  publishedAt?: string;
}

export interface VideoCounts {
  likeCount: number;
  commentCount: number;
  favoriteCount: number;
}

export interface VideoDetail extends VideoCounts {
  videoId: Id;
  authorId: Id;
  title: string;
  playbackUrl: string;
  coverUrl: string;
  durationSeconds: number;
  publishedAt: string;
}

export interface Comment {
  id: Id;
  videoId: Id;
  userId: Id;
  rootId: Id | null;
  parentId: Id | null;
  replyToUserId: Id | null;
  content: string;
  createdAt: string;
  /** Only set on top-level comments returned by the list. */
  replyCount: number | null;
  replies: Comment[] | null;
}

export interface UploadPlan {
  videoId: Id;
  /** True when the server already holds a file with this MD5 and size: nothing to upload. */
  instant: boolean;
  uploadId: string | null;
  partSize: number;
  partUrls: string[];
}

export type PublishStatus = 'UPLOADING' | 'TRANSCODING' | 'PUBLISHED' | 'FAILED';
