import { useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router';
import { CommentsPanel } from '../components/CommentsPanel';
import { DownIcon, UpIcon } from '../components/icons';
import { VideoStage } from '../components/VideoStage';
import { useHomeFeed } from '../state/homeFeed';

/** Fetch the next batch when this many slides are left. */
const AHEAD = 3;

export function HomePage() {
  const { source, items, exhausted, error, position, loadMore, switchTo } = useHomeFeed();
  const [active, setActive] = useState(position.current);
  const [commentsOpen, setCommentsOpen] = useState(false);
  const scroller = useRef<HTMLDivElement>(null);

  // Return to the slide the user left.
  useEffect(() => {
    const element = scroller.current!;
    element.scrollTop = position.current * element.clientHeight;
  }, [position]);

  useEffect(() => {
    if (!exhausted && !error && active >= items.length - AHEAD) loadMore();
  }, [active, items.length, exhausted, error, loadMore]);

  const onScroll = () => {
    const element = scroller.current!;
    const index = Math.round(element.scrollTop / element.clientHeight);
    position.current = index;
    setActive(index);
  };

  const step = useCallback((by: number) => {
    const element = scroller.current!;
    const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    element.scrollTo({
      top: (Math.round(element.scrollTop / element.clientHeight) + by) * element.clientHeight,
      behavior: reduced ? 'instant' : 'smooth',
    });
  }, []);

  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.target instanceof HTMLElement && event.target.closest('input, textarea, dialog')) return;
      if (event.key !== 'ArrowDown' && event.key !== 'ArrowUp') return;
      event.preventDefault();
      step(event.key === 'ArrowDown' ? 1 : -1);
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [step]);

  const start = (next: 'recommend' | 'hot') => {
    scroller.current!.scrollTop = 0;
    setActive(0);
    setCommentsOpen(false);
    switchTo(next);
  };

  const current = items[active];
  return (
    <div className="player-layout">
      <div className="feed" ref={scroller} onScroll={onScroll}>
        {items.map((video, index) => (
          <article className="slide" key={video.videoId}>
            {Math.abs(index - active) <= 1 && (
              <VideoStage videoId={video.videoId} active={index === active}
                          onComments={() => setCommentsOpen((open) => !open)} />
            )}
          </article>
        ))}
        {/* A new element per batch. The browser keeps the snapped element in view, so reusing this one
            would carry the viewer past the videos inserted before it. */}
        <article className="slide" key={`tail-${items.length}`}>
          <div className="stage stage-message">
            {error ? (
              <><p>{error}</p><button type="button" className="button" onClick={loadMore}>重试</button></>
            ) : !exhausted ? <p>加载中…</p> : source === 'hot' ? (
              <>
                <p>{items.length ? '热榜看完了' : '热榜还是空的'}</p>
                <button type="button" className="button" onClick={() => start('recommend')}>看看有没有新推荐</button>
              </>
            ) : (
              <>
                <p>暂时没有新的推荐了。推荐过的视频当天不会再出现。</p>
                <div className="stage-message-actions">
                  <button type="button" className="button" onClick={() => start('hot')}>看热榜</button>
                  <button type="button" className="button quiet" onClick={() => start('recommend')}>再找找新的</button>
                  <Link className="button quiet" to="/upload">上传一个</Link>
                </div>
              </>
            )}
          </div>
        </article>
      </div>
      <div className="feed-steps">
        <button type="button" className="icon-button" aria-label="上一个视频" disabled={active === 0} onClick={() => step(-1)}><UpIcon /></button>
        <button type="button" className="icon-button" aria-label="下一个视频" disabled={active >= items.length} onClick={() => step(1)}><DownIcon /></button>
      </div>
      {commentsOpen && current && (
        <CommentsPanel key={current.videoId} videoId={current.videoId} onClose={() => setCommentsOpen(false)} />
      )}
    </div>
  );
}
