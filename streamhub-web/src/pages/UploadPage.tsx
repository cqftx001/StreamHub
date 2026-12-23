import { useEffect, useRef, useState, type DragEvent, type FormEvent } from 'react';
import { Link, useLocation } from 'react-router';
import { describeError } from '../api/errors';
import type { Id } from '../api/types';
import { MAX_BYTES, MAX_TITLE, untilPublished, uploadVideo, type UploadProgress } from '../api/upload';
import { UploadIcon } from '../components/icons';
import { formatBytes } from '../format';

type Stage =
  | { name: 'choose' }
  | { name: 'sending'; progress: UploadProgress }
  | { name: 'transcoding'; videoId: Id; instant: boolean }
  | { name: 'published' | 'failed' | 'gone' | 'unknown'; videoId: Id };

const PHASES = { hashing: '正在计算文件指纹', uploading: '正在上传', finishing: '正在合并分片' };

const HEADINGS = {
  transcoding: '正在转码', published: '已发布', failed: '转码失败', gone: '作品已删除', unknown: '查不到转码状态',
};

export function UploadPage() {
  const [file, setFile] = useState<File | null>(null);
  const [preview, setPreview] = useState<string | null>(null);
  const [title, setTitle] = useState('');
  const [stage, setStage] = useState<Stage>({ name: 'choose' });
  const [error, setError] = useState<string | null>(null);
  const [dragging, setDragging] = useState(false);
  const job = useRef<AbortController>(null);

  // Leaving the page stops an unfinished upload. Transcoding continues on the server.
  useEffect(() => () => job.current?.abort(), []);
  useEffect(() => {
    if (!file) return;
    const url = URL.createObjectURL(file);
    setPreview(url);
    return () => { URL.revokeObjectURL(url); setPreview(null); };
  }, [file]);

  const choose = (chosen: File | undefined) => {
    if (!chosen) return;
    if (!chosen.type.startsWith('video/')) return setError('请选择视频文件');
    if (chosen.size === 0) return setError('这个文件是空的');
    if (chosen.size > MAX_BYTES) return setError(`文件有 ${formatBytes(chosen.size)}，最大支持 2 GB`);
    setError(null);
    setFile(chosen);
    setTitle((now) => now || chosen.name.replace(/\.[^.]+$/, '').slice(0, MAX_TITLE));
  };

  const drop = (event: DragEvent) => {
    event.preventDefault();
    setDragging(false);
    choose(event.dataTransfer.files[0]);
  };

  const follow = async (videoId: Id, instant: boolean, signal: AbortSignal) => {
    setStage({ name: 'transcoding', videoId, instant });
    setStage({ name: await untilPublished(videoId, signal), videoId });
  };

  const checkAgain = (videoId: Id) => {
    const controller = new AbortController();
    job.current = controller;
    // Rejects only when the user leaves the page.
    follow(videoId, false, controller.signal).catch(() => {});
  };

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (!file) return;
    const controller = new AbortController();
    job.current = controller;
    setError(null);
    try {
      const { videoId, instant } = await uploadVideo(file, title.trim(),
        (progress) => setStage({ name: 'sending', progress }), controller.signal);
      await follow(videoId, instant, controller.signal);
    } catch (failure) {
      setStage({ name: 'choose' });
      if (!controller.signal.aborted) setError(describeError(failure));
    }
  };

  const reset = () => {
    setFile(null);
    setTitle('');
    setStage({ name: 'choose' });
  };

  // "上传" clicked in the navigation while this page shows a finished upload: start a new one.
  const visit = useLocation().key;
  const seenVisit = useRef(visit);
  useEffect(() => {
    if (seenVisit.current === visit) return;
    seenVisit.current = visit;
    if (stage.name !== 'choose' && stage.name !== 'sending' && stage.name !== 'transcoding') reset();
  }, [visit, stage.name]);

  if (stage.name === 'choose' || stage.name === 'sending') {
    const sending = stage.name === 'sending' ? stage.progress : null;
    return (
      <div className="page upload">
        <h1>上传视频</h1>
        <form className="form" onSubmit={submit}>
          {file && preview ? (
            <div className="upload-preview">
              <video src={preview} controls muted playsInline />
              <p>{file.name} · {formatBytes(file.size)}
                {!sending && <button type="button" className="text-button" onClick={() => setFile(null)}>换一个</button>}
              </p>
            </div>
          ) : (
            <label className={dragging ? 'dropzone dragging' : 'dropzone'} onDrop={drop}
                   onDragOver={(event) => { event.preventDefault(); setDragging(true); }}
                   onDragLeave={() => setDragging(false)}>
              <UploadIcon width="36" height="36" />
              <b>选择视频，或拖到这里</b>
              <small>最大 2 GB</small>
              <input type="file" accept="video/*" onChange={(event) => choose(event.target.files?.[0])} />
            </label>
          )}
          <label>标题
            <input value={title} maxLength={MAX_TITLE} required disabled={!!sending}
                   onChange={(event) => setTitle(event.target.value)} />
          </label>
          {error && <p className="form-error" role="alert">{error}</p>}
          {sending ? (
            <div className="upload-progress">
              <label>{PHASES[sending.phase]} {Math.floor(sending.ratio * 100)}%
                <progress value={sending.ratio} max={1} />
              </label>
              <small>离开这个页面会中断上传</small>
              <button type="button" className="button quiet" onClick={() => job.current?.abort()}>取消上传</button>
            </div>
          ) : <button type="submit" className="button" disabled={!file || !title.trim()}>发布</button>}
        </form>
      </div>
    );
  }
  return (
    <div className="page upload">
      <h1>{HEADINGS[stage.name]}</h1>
      {stage.name === 'transcoding' && (
        <>
          <progress aria-label="转码中" />
          <p>{stage.instant ? '服务器上已有相同文件，跳过了上传。' : '文件已上传。'}现在离开也没关系，转码完成后会自动发布到你的主页。</p>
        </>
      )}
      {stage.name === 'published' && <p>作品已经出现在你的主页，粉丝会在关注流里看到它。</p>}
      {stage.name === 'failed' && <p>文件可能已损坏，或者格式不支持。换一个文件再试。</p>}
      {stage.name === 'gone' && <p>这个作品在转码期间被删除了，可以重新上传。</p>}
      {stage.name === 'unknown' && <p>连续几次查询都失败，检查网络和后端。文件已经传完，转码不受影响。</p>}
      <div className="upload-actions">
        {stage.name === 'unknown' && <button type="button" className="button" onClick={() => checkAgain(stage.videoId)}>再查一次</button>}
        {stage.name === 'published' && <Link className="button" to={`/v/${stage.videoId}`}>去观看</Link>}
        {stage.name !== 'transcoding' && <button type="button" className="button quiet" onClick={reset}>再传一个</button>}
      </div>
    </div>
  );
}
