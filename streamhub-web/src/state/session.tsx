import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { ApiError, refreshSession, setAccessToken, setSessionHandlers } from '../api/client';
import { auth, users } from '../api/endpoints';
import { describeError } from '../api/errors';
import type { UserProfile } from '../api/types';
import { rememberUser } from './users';

type State =
  | { status: 'restoring' }
  | { status: 'unavailable'; reason: string }
  | { status: 'anonymous' }
  | { status: 'signedIn'; me: UserProfile };

interface Session {
  state: State;
  signIn: (email: string, password: string) => Promise<void>;
  signOut: () => Promise<void>;
  setMe: (me: UserProfile) => void;
  restore: () => void;
}

const SessionContext = createContext<Session | null>(null);

export function useSession(): Session {
  return useContext(SessionContext)!;
}

/** For components rendered only after sign-in. */
export function useMe(): UserProfile {
  const { state } = useSession();
  if (state.status !== 'signedIn') throw new Error('useMe outside a signed-in page');
  return state.me;
}

export function SessionProvider({ children }: { children: ReactNode }) {
  const [state, setState] = useState<State>({ status: 'restoring' });

  const setMe = useCallback((me: UserProfile) => {
    rememberUser(me);
    setState({ status: 'signedIn', me });
  }, []);

  // The access token is gone after a reload; the HttpOnly refresh cookie brings the session back.
  const restore = useCallback(() => {
    setState({ status: 'restoring' });
    refreshSession()
      .then(users.me)
      .then(setMe)
      .catch((failure) => setState(
        failure instanceof ApiError && failure.status === 401
          ? { status: 'anonymous' }
          : { status: 'unavailable', reason: describeError(failure) }));
  }, [setMe]);

  useEffect(() => {
    setSessionHandlers({
      lost: () => setState({ status: 'anonymous' }),
      accountChanged: () => window.location.reload(),
    });
    restore();
  }, [restore]);

  const session = useMemo<Session>(() => ({
    state,
    setMe,
    restore,
    signIn: async (email, password) => {
      setAccessToken((await auth.login(email, password)).accessToken);
      setMe(await users.me());
    },
    // If the call fails the cookie is still valid, so the user stays signed in and sees the error.
    signOut: async () => {
      await auth.logout();
      setAccessToken(null);
      setState({ status: 'anonymous' });
    },
  }), [state, setMe, restore]);

  return <SessionContext value={session}>{children}</SessionContext>;
}
