import { useState, type FormEvent } from 'react';
import { useNavigate, useParams } from 'react-router';
import { videos } from '../api/endpoints';
import { describeError } from '../api/errors';
import type { Id, VideoDetail } from '../api/types';
import { MAX_TITLE } from '../api/upload';
import { CommentsPanel } from '../components/CommentsPanel';
import { Modal } from '../components/Modal';
import { VideoStage } from '../components/VideoStage';
import { useMe } from '../state/session';
import { useToast } from '../state/toast';

export function VideoPage() {
  const id = useParams().id!;
  return <Video key={id} id={id} />;
}

function Video({ id }: { id: Id }) {
  const me = useMe();
  const [detail, setDetail] = useState<VideoDetail | null>(null);
  const [managing, setManaging] = useState(false);
  const [version, setVersion] = useState(0);
  const [commentsOpen, setCommentsOpen] = useState(() => window.matchMedia('(min-width: 900px)').matches);
  return (
    <div className="player-layout">
      <VideoStage key={version} videoId={id} active={!managing} onDetail={setDetail}
                  onComments={() => setCommentsOpen((open) => !open)}
                  extra={detail?.authorId === me.userId
                    && <button type="button" className="button quiet" onClick={() => setManaging(true)}>管理作品</button>} />
      {commentsOpen && detail && <CommentsPanel videoId={id} onClose={() => setCommentsOpen(false)} />}
      {managing && detail && (
        <ManageVideo video={detail} onClose={() => setManaging(false)}
                     onRenamed={() => { setManaging(false); setVersion((now) => now + 1); }} />
      )}
    </div>
  );
}

function ManageVideo({ video, onClose, onRenamed }: {
  video: VideoDetail;
  onClose: () => void;
  onRenamed: () => void;
}) {
  const toast = useToast();
  const navigate = useNavigate();
  const [title, setTitle] = useState(video.title);
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);

  const run = async (action: () => Promise<unknown>, done: () => void) => {
    setBusy(true);
    try {
      await action();
      done();
    } catch (failure) {
      toast(describeError(failure));
      setBusy(false);
    }
  };
  const rename = (event: FormEvent) => {
    event.preventDefault();
    void run(() => videos.rename(video.videoId, title.trim()), () => { toast('标题已修改'); onRenamed(); });
  };
  const remove = () => run(() => videos.remove(video.videoId), () => {
    toast('作品已删除');
    navigate(`/u/${video.authorId}`, { replace: true });
  });

  return (
    <Modal title="管理作品" onClose={onClose}>
      <form className="form" onSubmit={rename}>
        <label>标题
          <input value={title} maxLength={MAX_TITLE} required onChange={(event) => setTitle(event.target.value)} />
        </label>
        <button type="submit" className="button" disabled={busy || !title.trim() || title.trim() === video.title}>保存标题</button>
      </form>
      <div className="danger">
        {confirming ? (
          <>
            <p>删除后无法恢复。</p>
            <button type="button" className="button destructive" disabled={busy} onClick={remove}>确认删除</button>
            <button type="button" className="button quiet" disabled={busy} onClick={() => setConfirming(false)}>取消</button>
          </>
        ) : <button type="button" className="text-button destructive" onClick={() => setConfirming(true)}>删除作品</button>}
      </div>
    </Modal>
  );
}
