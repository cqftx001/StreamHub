import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { Link } from 'react-router';
import { comments } from '../api/endpoints';
import { describeError } from '../api/errors';
import type { Comment, Id } from '../api/types';
import { formatAgo } from '../format';
import { useRelations } from '../state/relations';
import { addReply, dropReply, mergeReplies, toThread, type CommentThread } from '../state/replies';
import { useMe } from '../state/session';
import { useToast } from '../state/toast';
import { usePaged } from '../state/usePaged';
import { useUser } from '../state/users';
import { Avatar } from './Avatar';
import { CloseIcon } from './icons';
import { LoadMore } from './LoadMore';

const MAX_LENGTH = 500;

interface RowProps {
  comment: Comment;
  onReply: (comment: Comment, name: string) => void;
  onDelete: (comment: Comment) => void;
}

function CommentRow({ comment, onReply, onDelete }: RowProps) {
  const me = useMe();
  const author = useUser(comment.userId);
  // Answering the thread's top comment needs no "回复 X": the indentation already says so.
  const answered = useUser(comment.parentId !== comment.rootId ? comment.replyToUserId : null);
  const name = author?.nickname ?? ' ';
  return (
    <div className="comment">
      <Avatar id={comment.userId} name={author?.nickname} url={author?.avatarUrl} size={comment.rootId ? 24 : 34} />
      <div className="comment-main">
        <Link to={`/u/${comment.userId}`} className="comment-author">{name}</Link>
        <p>{answered && <span className="comment-to">回复 {answered.nickname}：</span>}{comment.content}</p>
        <div className="comment-actions">
          <time dateTime={comment.createdAt}>{formatAgo(comment.createdAt)}</time>
          <button type="button" onClick={() => onReply(comment, name)}>回复</button>
          {comment.userId === me.userId && <button type="button" onClick={() => onDelete(comment)}>删除</button>}
        </div>
      </div>
    </div>
  );
}

function Thread({ top, deleted, onChange, onReply, onDelete }: {
  top: CommentThread;
  deleted: ReadonlySet<Id>;
  onChange: (id: Id, change: (top: CommentThread) => CommentThread) => void;
} & Omit<RowProps, 'comment'>) {
  const toast = useToast();
  const [busy, setBusy] = useState(false);

  const expand = async () => {
    setBusy(true);
    try {
      const page = await comments.replies(top.id, top.repliesCursor);
      onChange(top.id, (now) => mergeReplies(now, page, deleted));
    } catch (failure) {
      toast(describeError(failure));
    } finally {
      setBusy(false);
    }
  };

  return (
    <li>
      <CommentRow comment={top} onReply={onReply} onDelete={onDelete} />
      <div className="replies">
        {top.replies.map((reply) => <CommentRow key={reply.id} comment={reply} onReply={onReply} onDelete={onDelete} />)}
        {top.moreReplies && (
          <button type="button" className="text-button" disabled={busy} onClick={expand}>展开更多回复</button>
        )}
      </div>
    </li>
  );
}

interface PanelProps {
  videoId: Id;
  onClose?: () => void;
}

export function CommentsPanel({ videoId, onClose }: PanelProps) {
  const toast = useToast();
  const { commented, commentsRevision } = useRelations();
  const [deleted] = useState(() => new Set<Id>());
  const closed = useRef(false);
  useEffect(() => {
    closed.current = false;
    return () => { closed.current = true; };
  }, []);
  // A new revision makes a new fetchPage, which reloads the list.
  const revision = commentsRevision(videoId);
  const fetchPage = useCallback(async (cursor: string | null) => {
    const page = await comments.list(videoId, cursor);
    return { ...page, items: page.items.map(toThread) };
  }, [videoId, revision]);
  const { items, setItems, status, error, loadMore } = usePaged<CommentThread>(
    fetchPage, useCallback((comment: Comment) => comment.id, []), deleted);
  const [draft, setDraft] = useState('');
  const [replyTo, setReplyTo] = useState<{ comment: Comment; name: string } | null>(null);
  const [sending, setSending] = useState(false);

  const change = (id: Id, apply: (top: CommentThread) => CommentThread) =>
    setItems((all) => all.map((item) => (item.id === id ? apply(item) : item)));

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    const content = draft.trim();
    if (!content || sending) return;
    setSending(true);
    try {
      const created = await comments.create(videoId, content, replyTo?.comment.id ?? null);
      commented(videoId, closed.current);
      if (created.rootId !== null) change(created.rootId, (top) => addReply(top, created, deleted));
      // A list that arrived first may already show it, and the user may have deleted it from there.
      else if (!deleted.has(created.id)) {
        setItems((all) => (all.some((top) => top.id === created.id) ? all : [toThread(created), ...all]));
      }
      // Keep what the user typed or picked while this was being sent.
      setDraft((now) => (now === draft ? '' : now));
      setReplyTo((now) => (now === replyTo ? null : now));
    } catch (failure) {
      toast(describeError(failure));
    } finally {
      setSending(false);
    }
  };

  const remove = async (comment: Comment) => {
    try {
      await comments.remove(comment.id);
    } catch (failure) {
      toast(describeError(failure));
      return;
    }
    deleted.add(comment.id);
    commented(videoId, closed.current);
    setReplyTo((now) => (now && (now.comment.id === comment.id || now.comment.rootId === comment.id) ? null : now));
    if (comment.rootId === null) {
      // The backend hides the whole thread with it.
      setItems((all) => all.filter((top) => top.id !== comment.id));
    } else change(comment.rootId, (top) => dropReply(top, comment.id));
  };

  return (
    <section className="comments" aria-label="评论">
      <header>
        <h2>评论</h2>
        {onClose && <button type="button" className="icon-button" aria-label="关闭评论" onClick={onClose}><CloseIcon /></button>}
      </header>
      <div className="comments-scroll">
        {status === 'end' && items.length === 0 && <p className="empty">还没有评论，来说第一句</p>}
        <ul>
          {items.map((top) => (
            <Thread key={top.id} top={top} deleted={deleted} onChange={change} onDelete={remove}
                    onReply={(comment, name) => setReplyTo({ comment, name })} />
          ))}
        </ul>
        <LoadMore status={status} error={error} onLoad={loadMore} />
      </div>
      <form onSubmit={submit}>
        {replyTo && (
          <div className="replying">回复 {replyTo.name}
            <button type="button" className="text-button" onClick={() => setReplyTo(null)}>取消</button>
          </div>
        )}
        <div className="comment-input">
          <input value={draft} maxLength={MAX_LENGTH} aria-label="评论内容"
                 placeholder={replyTo ? '写回复' : '写评论'} onChange={(event) => setDraft(event.target.value)} />
          <button type="submit" className="button" disabled={!draft.trim() || sending}>发送</button>
        </div>
      </form>
    </section>
  );
}
