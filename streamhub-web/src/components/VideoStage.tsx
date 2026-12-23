import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { Link } from 'react-router';
import { videos } from '../api/endpoints';
import { describeError } from '../api/errors';
import type { Id, VideoCounts, VideoDetail } from '../api/types';
import { formatAgo, formatCount, formatDuration } from '../format';
import { useRelations } from '../state/relations';
import { useUser } from '../state/users';
import { Avatar } from './Avatar';
import { FollowButton } from './FollowButton';
import { CommentIcon, HeartIcon, MutedIcon, PauseIcon, PlayIcon, SoundIcon, StarIcon } from './icons';

// Shared by all players, so sound stays on from one video to the next. Starts muted: browsers block
// autoplay with sound until the user interacts with the page.
let soundOn = false;

/** Each api instance caches counts for one second, so ask a second time once that has passed. */
const COUNT_CACHE_MS = 1200;

const typing = (target: EventTarget | null) =>
  target instanceof HTMLElement && target.closest('input, textarea, button, a, dialog') !== null;

interface Props {
  videoId: Id;
  /** Only the active stage plays and listens to the keyboard. */
  active: boolean;
  onComments: () => void;
  /** Tells the page who the author is, or that the video cannot be loaded. */
  onDetail?: (detail: VideoDetail) => void;
  extra?: ReactNode;
}

export function VideoStage({ videoId, active, onComments, onDetail, extra }: Props) {
  const relations = useRelations();
  const [detail, setDetail] = useState<VideoDetail | null>(null);
  const [counts, setCounts] = useState<VideoCounts>({ likeCount: 0, commentCount: 0, favoriteCount: 0 });
  const [error, setError] = useState<string | null>(null);
  const [likedAtLoad, setLikedAtLoad] = useState<{ like: boolean; favorite: boolean } | null>(null);
  const [playing, setPlaying] = useState(false);
  const [muted, setMuted] = useState(!soundOn);
  const [time, setTime] = useState(0);
  const video = useRef<HTMLVideoElement>(null);
  const loadedAt = useRef(0);
  const report = useRef(onDetail);
  report.current = onDetail;
  const author = useUser(detail?.authorId);

  // Counts always come from the server, never from adding up what happened here: a detail loaded meanwhile
  // may or may not include a comment whose response is still on its way. The latest request wins.
  const asked = useRef(0);
  const applied = useRef(0);
  const applyCounts = useCallback((ticket: number, answer: VideoCounts) => {
    if (ticket < applied.current) return;
    applied.current = ticket;
    setCounts(answer);
    setLikedAtLoad(null);
  }, []);

  const load = useCallback(async () => {
    loadedAt.current = Date.now();
    const ticket = ++asked.current;
    setError(null);
    try {
      const loaded = await videos.detail(videoId);
      setDetail(loaded);
      applyCounts(ticket, loaded);
      report.current?.(loaded);
    } catch (failure) {
      setError(describeError(failure));
    }
  }, [videoId, applyCounts]);
  useEffect(() => void load(), [load]);

  const revision = relations.countsRevision(videoId);
  const seenRevision = useRef(revision);
  useEffect(() => {
    if (seenRevision.current === revision) return;
    seenRevision.current = revision;
    const sync = () => {
      const ticket = ++asked.current;
      videos.stats(videoId).then((answer) => applyCounts(ticket, answer), () => {});
    };
    sync();
    const again = window.setTimeout(sync, COUNT_CACHE_MS);
    return () => window.clearTimeout(again);
  }, [revision, videoId, applyCounts]);

  const play = useCallback(() => {
    const player = video.current;
    if (!player) return;
    player.muted = !soundOn;
    setMuted(player.muted);
    player.play().catch((failure: DOMException) => {
      if (failure.name !== 'NotAllowedError' || player.muted) return;
      player.muted = true;
      setMuted(true);
      player.play().catch(() => {});
    });
  }, []);

  const playbackUrl = detail?.playbackUrl;
  useEffect(() => {
    if (!playbackUrl) return;
    if (active) play();
    else video.current?.pause();
  }, [active, playbackUrl, play]);

  const togglePlay = useCallback(() => {
    if (video.current?.paused) play();
    else video.current?.pause();
  }, [play]);

  const toggleSound = useCallback(() => {
    const player = video.current;
    if (!player) return;
    soundOn = player.muted;
    player.muted = !player.muted;
    setMuted(player.muted);
  }, []);

  useEffect(() => {
    if (!active) return;
    const onKey = (event: KeyboardEvent) => {
      if (typing(event.target) || event.ctrlKey || event.metaKey || event.altKey) return;
      if (event.key === ' ') {
        event.preventDefault();
        togglePlay();
      } else if (event.key.toLowerCase() === 'm') toggleSound();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [active, togglePlay, toggleSound]);

  const onVideoError = () => {
    // Playback URLs are signed for 30 minutes. Sign again, unless the URL is fresh: then the file is the problem.
    if (Date.now() - loadedAt.current > 60_000) void load();
    else setError('视频加载失败');
  };

  if (error) {
    return (
      <div className="stage stage-message">
        <p>{error}</p>
        <button type="button" className="button" onClick={() => void load()}>重试</button>
      </div>
    );
  }
  if (!detail) return <div className="stage stage-message">加载中…</div>;

  const liked = relations.has('like', videoId);
  const favorited = relations.has('favorite', videoId);
  // Until the server's number arrives, show a click at once as +1 or -1.
  const shift = (now: boolean, before: boolean | undefined) => (before === undefined ? 0 : Number(now) - Number(before));
  const toggle = async (kind: 'like' | 'favorite') => {
    setLikedAtLoad((before) => before ?? { like: liked, favorite: favorited });
    await relations.toggle(kind, videoId);
  };

  return (
    <div className="stage">
      <img className="stage-backdrop" src={detail.coverUrl} alt="" />
      <video ref={video} src={detail.playbackUrl} poster={detail.coverUrl} loop playsInline preload="auto"
             onClick={togglePlay} onPlay={() => setPlaying(true)} onPause={() => setPlaying(false)}
             onTimeUpdate={(event) => setTime(event.currentTarget.currentTime)}
             onLoadedMetadata={(event) => { if (time) event.currentTarget.currentTime = time; }}
             onError={onVideoError} />
      {!playing && active && <PlayIcon className="stage-paused" />}

      <div className="stage-rail">
        <button type="button" aria-pressed={liked} aria-label="点赞" className="rail-button like" onClick={() => void toggle('like')}>
          <HeartIcon /><span>{formatCount(Math.max(0, counts.likeCount + shift(liked, likedAtLoad?.like)))}</span>
        </button>
        <button type="button" aria-label="评论" className="rail-button" onClick={onComments}>
          <CommentIcon /><span>{formatCount(counts.commentCount)}</span>
        </button>
        <button type="button" aria-pressed={favorited} aria-label="收藏" className="rail-button favorite" onClick={() => void toggle('favorite')}>
          <StarIcon /><span>{formatCount(Math.max(0, counts.favoriteCount + shift(favorited, likedAtLoad?.favorite)))}</span>
        </button>
      </div>

      <div className="stage-info">
        <div className="stage-author">
          <Link to={`/u/${detail.authorId}`}>
            <Avatar id={detail.authorId} name={author?.nickname} url={author?.avatarUrl} size={36} />
            <span>{author?.nickname ?? ' '}</span>
          </Link>
          <FollowButton userId={detail.authorId} />
          {extra}
        </div>
        <h1>{detail.title}</h1>
        <time dateTime={detail.publishedAt}>{formatAgo(detail.publishedAt)}</time>
      </div>

      <div className="stage-controls">
        <button type="button" aria-label={playing ? '暂停' : '播放'} onClick={togglePlay}>{playing ? <PauseIcon /> : <PlayIcon />}</button>
        <input type="range" min={0} max={detail.durationSeconds || 1} step={0.1} value={Math.min(time, detail.durationSeconds || 1)} aria-label="播放进度"
               onChange={(event) => {
                 const to = Number(event.target.value);
                 setTime(to);
                 if (video.current) video.current.currentTime = to;
               }} />
        <span className="stage-time">{formatDuration(time)} / {formatDuration(detail.durationSeconds)}</span>
        <button type="button" aria-label={muted ? '打开声音' : '静音'} onClick={toggleSound}>{muted ? <MutedIcon /> : <SoundIcon />}</button>
      </div>
    </div>
  );
}
