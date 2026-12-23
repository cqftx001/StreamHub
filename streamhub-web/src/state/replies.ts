import type { Comment, Id, Page } from '../api/types';

/** A top-level comment with the replies shown under it, ordered by id (oldest first), each once. */
export interface CommentThread extends Comment {
  replies: Comment[];
  /**
   * Up to this reply the server's list is complete here. Not simply the last reply shown: a reply the
   * user just wrote is shown at once, while older ones before it may still be unloaded.
   */
  repliesCursor: Id | null;
  /** The server has replies after the cursor. */
  moreReplies: boolean;
}

// Responses can arrive in any order: a list may already hold a reply whose own POST is still open, or
// still hold one that has been deleted since. So everything goes through `combine`, which keeps each id
// once and drops deleted ones, and no count is kept, because a count cannot be corrected that way.
function combine(shown: Comment[], incoming: Comment[], deleted: ReadonlySet<Id>): Comment[] {
  const byId = new Map([...shown, ...incoming].map((reply) => [reply.id, reply]));
  return [...byId.values()]
    .filter((reply) => !deleted.has(reply.id))
    .sort((a, b) => (BigInt(a.id) < BigInt(b.id) ? -1 : 1));
}

export function toThread(top: Comment): CommentThread {
  const replies = top.replies ?? [];
  return {
    ...top,
    replies,
    repliesCursor: replies.at(-1)?.id ?? null,
    moreReplies: (top.replyCount ?? 0) > replies.length,
  };
}

export function addReply(top: CommentThread, reply: Comment, deleted: ReadonlySet<Id>): CommentThread {
  return { ...top, replies: combine(top.replies, [reply], deleted) };
}

export function dropReply(top: CommentThread, id: Id): CommentThread {
  return { ...top, replies: top.replies.filter((reply) => reply.id !== id) };
}

/** Adds the page that follows `repliesCursor`. */
export function mergeReplies(top: CommentThread, page: Page<Comment>, deleted: ReadonlySet<Id>): CommentThread {
  return {
    ...top,
    replies: combine(top.replies, page.items, deleted),
    repliesCursor: page.items.at(-1)?.id ?? top.repliesCursor,
    moreReplies: page.nextCursor !== null,
  };
}
