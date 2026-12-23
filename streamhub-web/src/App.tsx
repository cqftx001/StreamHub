import type { ReactNode } from 'react';
import { Link, NavLink, Route, Routes } from 'react-router';
import { FollowingIcon, HomeIcon, ProfileIcon, UploadIcon } from './components/icons';
import { AuthPage } from './pages/AuthPage';
import { FollowingPage } from './pages/FollowingPage';
import { HomePage } from './pages/HomePage';
import { ProfilePage } from './pages/ProfilePage';
import { UploadPage } from './pages/UploadPage';
import { VideoPage } from './pages/VideoPage';
import { HomeFeedProvider } from './state/homeFeed';
import { RelationsProvider } from './state/relations';
import { useMe, useSession } from './state/session';

function Shell({ children }: { children: ReactNode }) {
  const me = useMe();
  return (
    <div className="shell">
      <nav className="nav" aria-label="主导航">
        <Link to="/" className="brand"><img src="/favicon.svg" alt="" width="28" height="28" />StreamHub</Link>
        <NavLink to="/" end><HomeIcon />推荐</NavLink>
        <NavLink to="/following"><FollowingIcon />关注</NavLink>
        <NavLink to="/upload"><UploadIcon />上传</NavLink>
        <NavLink to={`/u/${me.userId}`}><ProfileIcon />我的</NavLink>
      </nav>
      <main>{children}</main>
    </div>
  );
}

export function App() {
  const { state, restore } = useSession();
  if (state.status === 'restoring') return <div className="splash">加载中…</div>;
  if (state.status === 'unavailable') {
    return (
      <div className="splash">
        <p>{state.reason}</p>
        <button type="button" className="button" onClick={restore}>重试</button>
      </div>
    );
  }
  // No redirect: the URL stays, so signing in lands on the page the user asked for.
  if (state.status === 'anonymous') return <AuthPage />;
  return (
    // Keyed by account: signing in as someone else starts with empty feeds and relations.
    <RelationsProvider key={state.me.userId}>
      <HomeFeedProvider>
        <Shell>
          <Routes>
            <Route index element={<HomePage />} />
            <Route path="following" element={<FollowingPage />} />
            <Route path="upload" element={<UploadPage />} />
            <Route path="u/:id" element={<ProfilePage />} />
            <Route path="v/:id" element={<VideoPage />} />
            <Route path="*" element={<div className="empty">没有这个页面。<Link to="/">回到推荐</Link></div>} />
          </Routes>
        </Shell>
      </HomeFeedProvider>
    </RelationsProvider>
  );
}
