import type { Id } from '../api/types';
import { useRelations } from '../state/relations';
import { useMe } from '../state/session';

export function FollowButton({ userId, onChanged }: { userId: Id; onChanged?: (following: boolean) => void }) {
  const me = useMe();
  const relations = useRelations();
  if (me.userId === userId) return null;
  const following = relations.has('follow', userId);
  return (
    <button type="button" className={following ? 'button quiet' : 'button'} aria-pressed={following}
            onClick={async () => { if (await relations.toggle('follow', userId)) onChanged?.(!following); }}>
      {following ? '已关注' : '关注'}
    </button>
  );
}
