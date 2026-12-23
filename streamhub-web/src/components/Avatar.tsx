import { useState } from 'react';
import type { Id } from '../api/types';

const TINTS = ['#2446e8', '#0f766e', '#a8400f', '#7a2fb5', '#a3174f', '#3c5a14'];

export function Avatar({ id, name, url, size = 40 }: { id: Id; name?: string; url?: string | null; size?: number }) {
  const [broken, setBroken] = useState<string | null>(null);
  const style = { width: size, height: size, fontSize: size * 0.42 };
  if (url && broken !== url) {
    return <img className="avatar" src={url} alt="" style={style} onError={() => setBroken(url)}
                referrerPolicy="no-referrer" />;
  }
  return (
    <span className="avatar" aria-hidden="true" style={{ ...style, background: TINTS[Number(id.slice(-3)) % TINTS.length] }}>
      {name ? [...name][0].toUpperCase() : ''}
    </span>
  );
}
