import { useCallback, type ReactNode } from 'react';
import { Link } from 'react-router';
import type { Page, VideoCard } from '../api/types';
import { formatAgo, formatDuration } from '../format';
import { usePaged } from '../state/usePaged';
import { useUser } from '../state/users';
import { Avatar } from './Avatar';
import { LoadMore } from './LoadMore';

function Card({ video, showAuthor }: { video: VideoCard; showAuthor: boolean }) {
  const author = useUser(showAuthor ? video.authorId : null);
  return (
    <li className="card">
      <Link to={`/v/${video.videoId}`} className="card-cover">
        <img src={video.coverUrl} alt="" loading="lazy" />
        <span className="card-duration">{formatDuration(video.durationSeconds)}</span>
      </Link>
      <Link to={`/v/${video.videoId}`} className="card-title">{video.title}</Link>
      <div className="card-meta">
        {showAuthor && video.authorId && (
          <Link to={`/u/${video.authorId}`} className="card-author">
            <Avatar id={video.authorId} name={author?.nickname} url={author?.avatarUrl} size={20} />
            <span>{author?.nickname ?? ' '}</span>
          </Link>
        )}
        {video.publishedAt && <time dateTime={video.publishedAt}>{formatAgo(video.publishedAt)}</time>}
      </div>
    </li>
  );
}

interface Props {
  /** Must be stable (useCallback or a module function). */
  fetchPage: (cursor: string | null) => Promise<Page<VideoCard>>;
  showAuthor?: boolean;
  empty: ReactNode;
}

export function VideoGrid({ fetchPage, showAuthor = false, empty }: Props) {
  const { items, status, error, loadMore } = usePaged(fetchPage, useCallback((v: VideoCard) => v.videoId, []));
  if (status === 'end' && items.length === 0) return <div className="empty">{empty}</div>;
  return (
    <>
      <ul className="grid">
        {items.map((video) => <Card key={video.videoId} video={video} showAuthor={showAuthor} />)}
      </ul>
      <LoadMore status={status} error={error} onLoad={loadMore} />
    </>
  );
}
