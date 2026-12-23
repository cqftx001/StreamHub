import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { users, videos } from '../api/endpoints';
import { describeError } from '../api/errors';
import type { Id } from '../api/types';
import { useMe } from './session';
import { useToast } from './toast';

type Kind = 'follow' | 'like' | 'favorite';

interface Relations {
  has: (kind: Kind, id: Id) => boolean;
  /** Applies at once, rolls back if the call fails. Resolves to whether it succeeded. */
  toggle: (kind: Kind, id: Id) => Promise<boolean>;
  /** Grows whenever a like, favorite or comment of mine on this video succeeds: its counts are out of date. */
  countsRevision: (videoId: Id) => number;
  /** Grows when a comment call ends after its panel was closed: a list loaded meanwhile may have missed it. */
  commentsRevision: (videoId: Id) => number;
  commented: (videoId: Id, panelClosed: boolean) => void;
}

const CALLS = { follow: users.follow, like: videos.like, favorite: videos.favorite };
const LIKE_PAGES = 4;

const RelationsContext = createContext<Relations | null>(null);

export const useRelations = () => useContext(RelationsContext)!;

/**
 * No endpoint says "do I like / follow / favorite this". Follows come from my following list, likes from
 * my latest 200 likes. Nothing lists favorites, so those are only known for this page's lifetime.
 */
export function RelationsProvider({ children }: { children: ReactNode }) {
  const { userId } = useMe();
  const toast = useToast();
  const [state, setState] = useState<Record<string, boolean>>({});
  // Kept here, above the pages, because a call can end after the player or panel that made it is gone.
  const [revisions, setRevisions] = useState<Record<string, number>>({});
  const bump = useCallback((key: string) => setRevisions((now) => ({ ...now, [key]: (now[key] ?? 0) + 1 })), []);
  const stateRef = useRef(state);
  stateRef.current = state;
  const pending = useRef(new Set<string>());

  useEffect(() => {
    let live = true;
    // What the user did meanwhile wins over the list.
    const add = (kind: Kind, ids: Id[]) => live && setState((now) =>
      ({ ...Object.fromEntries(ids.map((id) => [`${kind}:${id}`, true])), ...now }));
    const loadFollows = async () => {
      let cursor: string | null = null;
      do {
        const page = await users.followings(userId, cursor, 1000);
        add('follow', page.items);
        cursor = page.nextCursor;
      } while (cursor && live);
    };
    const loadLikes = async () => {
      let cursor: string | null = null;
      for (let i = 0; i < LIKE_PAGES && live; i++) {
        const page = await users.likes(cursor, 50);
        add('like', page.items.map((video) => video.videoId));
        cursor = page.nextCursor;
        if (!cursor) break;
      }
    };
    Promise.all([loadFollows(), loadLikes()]).catch((failure) => live && toast(describeError(failure)));
    return () => { live = false; };
  }, [userId, toast]);

  const toggle = useCallback(async (kind: Kind, id: Id) => {
    const key = `${kind}:${id}`;
    if (pending.current.has(key)) return false;
    pending.current.add(key);
    const next = !stateRef.current[key];
    setState((now) => ({ ...now, [key]: next }));
    try {
      await CALLS[kind](id, next);
      if (kind !== 'follow') bump(`counts:${id}`);
      return true;
    } catch (failure) {
      setState((now) => ({ ...now, [key]: !next }));
      toast(describeError(failure));
      return false;
    } finally {
      pending.current.delete(key);
    }
  }, [toast, bump]);

  const commented = useCallback((videoId: Id, panelClosed: boolean) => {
    bump(`counts:${videoId}`);
    if (panelClosed) bump(`comments:${videoId}`);
  }, [bump]);

  const relations = useMemo<Relations>(() => ({
    has: (kind, id) => state[`${kind}:${id}`] ?? false,
    toggle,
    countsRevision: (videoId) => revisions[`counts:${videoId}`] ?? 0,
    commentsRevision: (videoId) => revisions[`comments:${videoId}`] ?? 0,
    commented,
  }), [state, toggle, revisions, commented]);
  return <RelationsContext value={relations}>{children}</RelationsContext>;
}
