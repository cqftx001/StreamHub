import { useEffect, useRef } from 'react';

interface Props {
  status: 'loading' | 'more' | 'end' | 'error';
  error: string;
  onLoad: () => void;
}

/** Loads the next page when it scrolls into view. */
export function LoadMore({ status, error, onLoad }: Props) {
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (status !== 'more') return;
    const observer = new IntersectionObserver((entries) => {
      if (entries.some((entry) => entry.isIntersecting)) onLoad();
    }, { rootMargin: '400px' });
    observer.observe(ref.current!);
    return () => observer.disconnect();
  }, [status, onLoad]);
  return (
    <div ref={ref} className="load-more">
      {status === 'loading' && '加载中…'}
      {status === 'error' && <>{error}<button type="button" className="button quiet" onClick={onLoad}>重试</button></>}
    </div>
  );
}
