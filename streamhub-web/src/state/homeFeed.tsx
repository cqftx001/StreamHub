import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { feed } from '../api/endpoints';
import { describeError } from '../api/errors';
import type { Id, VideoCard } from '../api/types';
import { useMe } from './session';

export type Source = 'recommend' | 'hot';

interface HomeFeed {
  source: Source;
  items: VideoCard[];
  /** Several empty answers in a row: nothing new right now (a video already served today is not repeated). */
  exhausted: boolean;
  error: string | null;
  /** Slide to come back to. */
  position: { current: number };
  loadMore: () => void;
  switchTo: (source: Source) => void;
}

/**
 * One empty page does not mean the end. When recall misses its 50 ms budget, as the first requests after
 * a backend start do, the api answers from its hot snapshot, which can be empty.
 */
async function recommendOrRetry() {
  for (const delay of [300, 1000]) {
    const page = await feed.recommend();
    if (page.items.length > 0) return page;
    await new Promise((resolve) => setTimeout(resolve, delay));
  }
  return feed.recommend();
}

const HomeFeedContext = createContext<HomeFeed | null>(null);

export const useHomeFeed = () => useContext(HomeFeedContext)!;

interface Saved {
  source: Source;
  items: VideoCard[];
  exhausted: boolean;
  position: number;
}

const storageKey = (userId: Id) => `streamhub-home:${userId}`;

function restore(userId: Id): Saved {
  try {
    const saved = sessionStorage.getItem(storageKey(userId));
    if (saved) return JSON.parse(saved);
  } catch {
    // Storage is off or the entry is damaged: start with an empty feed.
  }
  return { source: 'recommend', items: [], exhausted: false, position: 0 };
}

/**
 * Lives above the router: serving a video marks it as seen, so throwing the list away when the user opens
 * a profile would lose those videos for the day. For the same reason it survives a reload of the tab.
 */
export function HomeFeedProvider({ children }: { children: ReactNode }) {
  const { userId } = useMe();
  const [saved] = useState(() => restore(userId));
  const [source, setSource] = useState(saved.source);
  const [items, setItems] = useState(saved.items);
  const [exhausted, setExhausted] = useState(saved.exhausted);
  const [error, setError] = useState<string | null>(null);
  const position = useRef(saved.position);
  const shown = useRef(saved.items);
  const loading = useRef<Source | null>(null);
  const current = useRef<Source>(saved.source);

  useEffect(() => {
    const save = () => {
      const now: Saved = { source, items, exhausted, position: position.current };
      try {
        sessionStorage.setItem(storageKey(userId), JSON.stringify(now));
      } catch {
        // Storage is off or full: the feed just does not survive the reload.
      }
    };
    window.addEventListener('pagehide', save);
    return () => window.removeEventListener('pagehide', save);
  }, [userId, source, items, exhausted]);

  const load = useCallback(async (from: Source) => {
    if (loading.current === from) return;
    loading.current = from;
    setError(null);
    try {
      const page = await (from === 'hot' ? feed.hot() : recommendOrRetry());
      if (current.current !== from) return;
      // The fallback snapshot can repeat videos that are already in the list.
      const known = new Set(shown.current.map((video) => video.videoId));
      const added = page.items.filter((video) => !known.has(video.videoId));
      shown.current = [...shown.current, ...added];
      setItems(shown.current);
      setExhausted(from === 'hot' || added.length === 0);
    } catch (failure) {
      if (current.current === from) setError(describeError(failure));
    } finally {
      if (loading.current === from) loading.current = null;
    }
  }, []);

  const switchTo = useCallback((next: Source) => {
    current.current = next;
    position.current = 0;
    setSource(next);
    shown.current = [];
    setItems([]);
    setExhausted(false);
    void load(next);
  }, [load]);

  const value = useMemo<HomeFeed>(() => ({
    source, items, exhausted, error, position, switchTo, loadMore: () => void load(source),
  }), [source, items, exhausted, error, switchTo, load]);
  return <HomeFeedContext value={value}>{children}</HomeFeedContext>;
}
