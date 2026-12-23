import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { Link, useParams } from 'react-router';
import { users } from '../api/endpoints';
import { describeError } from '../api/errors';
import type { Id, UserProfile } from '../api/types';
import { Avatar } from '../components/Avatar';
import { FollowButton } from '../components/FollowButton';
import { LoadMore } from '../components/LoadMore';
import { Modal } from '../components/Modal';
import { VideoGrid } from '../components/VideoGrid';
import { formatCount } from '../format';
import { useMe, useSession } from '../state/session';
import { useToast } from '../state/toast';
import { usePaged } from '../state/usePaged';
import { rememberUser, useUser } from '../state/users';

type ListKind = 'followers' | 'followings';

export function ProfilePage() {
  const id = useParams().id!;
  return <Profile key={id} id={id} />;
}

function Profile({ id }: { id: Id }) {
  const me = useMe();
  const { signOut } = useSession();
  const toast = useToast();
  const mine = me.userId === id;
  const [profile, setProfile] = useState<UserProfile | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [tab, setTab] = useState<'works' | 'likes'>('works');
  const [editing, setEditing] = useState(false);
  const [list, setList] = useState<ListKind | null>(null);

  // Always fresh here: the shared cache may hold old follower counts.
  // Following and unfollowing quickly starts several loads; only the last one counts.
  const asked = useRef(0);
  const load = useCallback(() => {
    const ticket = ++asked.current;
    setError(null);
    users.get(id).then((loaded) => {
      if (ticket !== asked.current) return;
      rememberUser(loaded);
      setProfile(loaded);
    }, (failure) => ticket === asked.current && setError(describeError(failure)));
  }, [id]);
  useEffect(load, [load]);

  const works = useCallback((cursor: string | null) => users.videos(id, cursor), [id]);
  const likes = useCallback((cursor: string | null) => users.likes(cursor), []);

  if (error) {
    return <div className="empty"><p>{error}</p><button type="button" className="button quiet" onClick={load}>重试</button></div>;
  }
  if (!profile) return <div className="empty">加载中…</div>;

  return (
    <div className="page">
      <header className="profile">
        <Avatar id={id} name={profile.nickname} url={profile.avatarUrl} size={88} />
        <div className="profile-main">
          <h1>{profile.nickname}</h1>
          <div className="profile-counts">
            <button type="button" onClick={() => setList('followings')}><b>{formatCount(profile.followingCount)}</b> 关注</button>
            <button type="button" onClick={() => setList('followers')}><b>{formatCount(profile.followerCount)}</b> 粉丝</button>
          </div>
          {profile.bio && <p>{profile.bio}</p>}
        </div>
        <div className="profile-actions">
          <FollowButton userId={id} onChanged={load} />
          {mine && (
            <>
              <button type="button" className="button quiet" onClick={() => setEditing(true)}>编辑资料</button>
              <button type="button" className="button quiet"
                      onClick={() => signOut().catch((failure) => toast(describeError(failure)))}>退出登录</button>
            </>
          )}
        </div>
      </header>

      {mine && (
        <div className="tabs" role="group" aria-label="内容">
          <button type="button" aria-pressed={tab === 'works'} onClick={() => setTab('works')}>作品</button>
          <button type="button" aria-pressed={tab === 'likes'} onClick={() => setTab('likes')}>赞过</button>
        </div>
      )}
      {tab === 'works'
        ? <VideoGrid key="works" fetchPage={works}
                     empty={mine ? <p>还没有作品。<Link to="/upload">上传第一个</Link></p> : <p>还没有作品</p>} />
        : <VideoGrid key="likes" fetchPage={likes} showAuthor empty={<p>还没有赞过视频。刚点的赞要过几秒才会出现在这里。</p>} />}

      {editing && <EditProfile profile={profile} onClose={() => setEditing(false)}
                               onSaved={(saved) => { setProfile(saved); setEditing(false); }} />}
      {list && <PeopleList id={id} kind={list} onClose={() => { setList(null); load(); }} />}
    </div>
  );
}

function EditProfile({ profile, onClose, onSaved }: {
  profile: UserProfile;
  onClose: () => void;
  onSaved: (profile: UserProfile) => void;
}) {
  const { setMe } = useSession();
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const text = (name: string) => String(form.get(name)).trim();
    setBusy(true);
    try {
      const saved = await users.update({ nickname: text('nickname'), bio: text('bio'), avatarUrl: text('avatarUrl') || null });
      setMe(saved);
      onSaved(saved);
    } catch (failure) {
      setError(describeError(failure));
      setBusy(false);
    }
  };

  return (
    <Modal title="编辑资料" onClose={onClose}>
      <form className="form" onSubmit={submit}>
        <label>昵称<input name="nickname" defaultValue={profile.nickname} maxLength={40} required pattern=".*\S.*" /></label>
        <label>简介<textarea name="bio" defaultValue={profile.bio} maxLength={200} rows={3} /></label>
        <label>头像链接
          <input name="avatarUrl" type="url" pattern="https?://\S+" maxLength={512} placeholder="https://"
                 defaultValue={profile.avatarUrl ?? ''} />
          <small>填图片网址，留空则用昵称首字</small>
        </label>
        {error && <p className="form-error" role="alert">{error}</p>}
        <button type="submit" className="button" disabled={busy}>保存</button>
      </form>
    </Modal>
  );
}

function PeopleList({ id, kind, onClose }: { id: Id; kind: ListKind; onClose: () => void }) {
  const fetchPage = useCallback((cursor: string | null) => users[kind](id, cursor), [id, kind]);
  const { items, status, error, loadMore } = usePaged(fetchPage, useCallback((userId: Id) => userId, []));
  return (
    <Modal title={kind === 'followers' ? '粉丝' : '关注'} onClose={onClose}>
      {status === 'end' && items.length === 0 && <p className="empty">还没有人</p>}
      <ul className="people">{items.map((userId) => <Person key={userId} id={userId} onOpen={onClose} />)}</ul>
      <LoadMore status={status} error={error} onLoad={loadMore} />
    </Modal>
  );
}

function Person({ id, onOpen }: { id: Id; onOpen: () => void }) {
  const user = useUser(id);
  return (
    <li>
      <Link to={`/u/${id}`} onClick={onOpen}>
        <Avatar id={id} name={user?.nickname} url={user?.avatarUrl} size={36} />
        <span>{user?.nickname ?? ' '}</span>
      </Link>
      <FollowButton userId={id} />
    </li>
  );
}
