import { useEffect, useState } from 'react';
import { users } from '../api/endpoints';
import type { Id, UserProfile } from '../api/types';

// Feeds and comments carry only user ids. Each profile is fetched once and shared.
const cache = new Map<Id, Promise<UserProfile>>();

export function loadUser(id: Id): Promise<UserProfile> {
  let found = cache.get(id);
  if (!found) {
    found = users.get(id);
    cache.set(id, found);
    found.catch(() => cache.delete(id));
  }
  return found;
}

export function rememberUser(profile: UserProfile) {
  cache.set(profile.userId, Promise.resolve(profile));
}

export function useUser(id: Id | null | undefined): UserProfile | null {
  const [user, setUser] = useState<UserProfile | null>(null);
  useEffect(() => {
    if (!id) return;
    let live = true;
    loadUser(id).then((profile) => live && setUser(profile), () => {});
    return () => { live = false; };
  }, [id]);
  return user?.userId === id ? user : null;
}
