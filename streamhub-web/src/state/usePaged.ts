import { useCallback, useEffect, useRef, useState } from 'react';
import { describeError } from '../api/errors';
import type { Page } from '../api/types';

const NOTHING: ReadonlySet<string> = new Set();

/**
 * Cursor pagination. `fetchPage` must be stable (useCallback); a new one starts over. Ids in `deleted`
 * are left out of arriving pages: a page requested before a deletion still contains the item.
 */
export function usePaged<T>(fetchPage: (cursor: string | null) => Promise<Page<T>>, idOf: (item: T) => string,
                            deleted: ReadonlySet<string> = NOTHING) {
  const [items, setItems] = useState<T[]>([]);
  const [status, setStatus] = useState<'loading' | 'more' | 'end' | 'error'>('loading');
  const [error, setError] = useState('');
  const cursor = useRef<string | null>(null);
  const run = useRef(0);
  const busy = useRef(false);
  const id = useRef(idOf);
  id.current = idOf;

  const loadMore = useCallback(async () => {
    if (busy.current) return;
    busy.current = true;
    const mine = run.current;
    setStatus('loading');
    try {
      const page = await fetchPage(cursor.current);
      if (mine !== run.current) return;
      cursor.current = page.nextCursor;
      setItems((before) => {
        const known = new Set(before.map(id.current));
        return [...before, ...page.items.filter((item) => {
          const itemId = id.current(item);
          return !known.has(itemId) && !deleted.has(itemId);
        })];
      });
      setStatus(page.nextCursor ? 'more' : 'end');
    } catch (failure) {
      if (mine !== run.current) return;
      setError(describeError(failure));
      setStatus('error');
    } finally {
      if (mine === run.current) busy.current = false;
    }
  }, [fetchPage, deleted]);

  const reload = useCallback(() => {
    run.current++;
    busy.current = false;
    cursor.current = null;
    setItems([]);
    void loadMore();
  }, [loadMore]);

  useEffect(() => {
    reload();
    return () => { run.current++; };
  }, [reload]);

  return { items, setItems, status, error, loadMore, reload };
}
