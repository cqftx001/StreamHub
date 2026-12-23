import { useState, type FormEvent } from 'react';
import { auth } from '../api/endpoints';
import { describeError } from '../api/errors';
import { useSession } from '../state/session';

export function AuthPage() {
  const { signIn } = useSession();
  const [mode, setMode] = useState<'login' | 'register'>('login');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const registering = mode === 'register';

  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const email = String(form.get('email')).trim();
    const password = String(form.get('password'));
    setBusy(true);
    setError(null);
    try {
      if (registering) {
        await auth.register(email, password);
        // Registered now: if signing in fails, a second try must not register again.
        setMode('login');
      }
      await signIn(email, password);
    } catch (failure) {
      setError(describeError(failure));
      setBusy(false);
    }
  };

  return (
    <div className="auth">
      <form onSubmit={submit}>
        <p className="brand"><img src="/favicon.svg" alt="" width="28" height="28" />StreamHub</p>
        <h1>{registering ? '注册账号' : '登录'}</h1>
        <label>邮箱
          <input name="email" type="email" autoComplete="email" maxLength={254} required autoFocus />
        </label>
        <label>密码
          <input name="password" type="password" minLength={registering ? 8 : undefined} maxLength={64} required
                 autoComplete={registering ? 'new-password' : 'current-password'} />
          {registering && <small>8 到 64 个字符</small>}
        </label>
        {error && <p className="form-error" role="alert">{error}</p>}
        <button type="submit" className="button" disabled={busy}>
          {registering ? '注册并登录' : '登录'}
        </button>
        <button type="button" className="text-button" disabled={busy}
                onClick={() => { setMode(registering ? 'login' : 'register'); setError(null); }}>
          {registering ? '已有账号，去登录' : '没有账号，去注册'}
        </button>
      </form>
    </div>
  );
}
