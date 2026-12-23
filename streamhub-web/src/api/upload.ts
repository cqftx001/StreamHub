import { createMD5 } from 'hash-wasm';
import { ApiError } from './client';
import { uploads, videos, viaProxy } from './endpoints';
import type { Id } from './types';

/** Mirrors the limits of InitUpload. */
export const MAX_BYTES = 2 * 1024 ** 3;
export const MAX_TITLE = 120;

const HASH_CHUNK = 8 * 1024 * 1024;
const PARALLEL_PARTS = 3;
const ATTEMPTS = 3;

export type PutPart = (url: string, body: Blob, onSent: (bytes: number) => void, signal: AbortSignal) =>
  Promise<string>;

export interface UploadProgress {
  phase: 'hashing' | 'uploading' | 'finishing';
  /** 0 to 1 within the phase. */
  ratio: number;
}

export async function md5(file: Blob, onProgress: (ratio: number) => void, signal: AbortSignal): Promise<string> {
  const hasher = await createMD5();
  for (let start = 0; start < file.size; start += HASH_CHUNK) {
    signal.throwIfAborted();
    hasher.update(new Uint8Array(await file.slice(start, start + HASH_CHUNK).arrayBuffer()));
    onProgress(Math.min(1, (start + HASH_CHUNK) / file.size));
  }
  return hasher.digest();
}

/** XMLHttpRequest because fetch does not report upload progress. */
const putPart: PutPart = (url, body, onSent, signal) =>
  new Promise((resolve, reject) => {
    signal.throwIfAborted();
    const xhr = new XMLHttpRequest();
    const abort = () => xhr.abort();
    const settle = (finish: () => void) => () => {
      signal.removeEventListener('abort', abort);
      finish();
    };
    xhr.open('PUT', url);
    xhr.upload.onprogress = (event) => onSent(event.loaded);
    xhr.onload = settle(() => {
      const etag = xhr.getResponseHeader('ETag');
      if (xhr.status === 200 && etag) resolve(etag);
      else reject(new Error(`对象存储拒绝了分片（HTTP ${xhr.status}）`));
    });
    xhr.onerror = settle(() => reject(new Error('上传中断，检查网络和对象存储')));
    xhr.onabort = settle(() => reject(signal.reason));
    signal.addEventListener('abort', abort);
    xhr.send(body);
  });

/** Sends every part, a few at a time, retrying each on its own. Returns ETags in part order. */
export async function sendParts(file: Blob, partSize: number, urls: string[], onProgress: (ratio: number) => void,
                                signal: AbortSignal, put: PutPart = putPart): Promise<string[]> {
  const etags = new Array<string>(urls.length);
  const sent = new Array<number>(urls.length).fill(0);
  // One failed part ends the upload, so stop the others too.
  const stop = new AbortController();
  const either = AbortSignal.any([signal, stop.signal]);
  let next = 0;
  const worker = async () => {
    while (next < urls.length) {
      const index = next++;
      const body = file.slice(index * partSize, (index + 1) * partSize);
      for (let attempt = 1; ; attempt++) {
        try {
          etags[index] = await put(viaProxy(urls[index]), body, (bytes) => {
            sent[index] = bytes;
            onProgress(sent.reduce((a, b) => a + b, 0) / file.size);
          }, either);
          break;
        } catch (failure) {
          if (either.aborted || attempt === ATTEMPTS) throw failure;
        }
      }
    }
  };
  try {
    await Promise.all(Array.from({ length: Math.min(PARALLEL_PARTS, urls.length) }, worker));
  } catch (failure) {
    stop.abort();
    throw failure;
  }
  return etags;
}

/** Hash, init, send parts, complete. The file goes straight to object storage, never through the api. */
export async function uploadVideo(file: File, title: string, onProgress: (progress: UploadProgress) => void,
                                  signal: AbortSignal): Promise<{ videoId: Id; instant: boolean }> {
  onProgress({ phase: 'hashing', ratio: 0 });
  const digest = await md5(file, (ratio) => onProgress({ phase: 'hashing', ratio }), signal);
  const plan = await uploads.init({ md5: digest, size: file.size, title }, signal);
  if (plan.instant || plan.uploadId === null) return { videoId: plan.videoId, instant: true };
  onProgress({ phase: 'uploading', ratio: 0 });
  const etags = await sendParts(file, plan.partSize, plan.partUrls,
    (ratio) => onProgress({ phase: 'uploading', ratio }), signal);
  onProgress({ phase: 'finishing', ratio: 1 });
  await uploads.complete({
    videoId: plan.videoId,
    uploadId: plan.uploadId,
    parts: etags.map((etag, index) => ({ partNumber: index + 1, etag })),
  }, signal);
  return { videoId: plan.videoId, instant: false };
}

const wait = (ms: number, signal: AbortSignal) => new Promise<void>((resolve, reject) => {
  const timer = setTimeout(resolve, ms);
  signal.addEventListener('abort', () => { clearTimeout(timer); reject(signal.reason); }, { once: true });
});

const MAX_FAILED_POLLS = 6;

/**
 * Polls until transcoding ends. One failed poll says nothing about the video, so it backs off and tries
 * again; after several in a row the answer is `unknown`. `gone` means the video was deleted meanwhile.
 */
export async function untilPublished(id: Id, signal: AbortSignal): Promise<'published' | 'failed' | 'gone' | 'unknown'> {
  let failures = 0;
  for (let delay = 1000; ; delay = Math.min(delay * 1.5, 5000)) {
    await wait(delay, signal);
    try {
      const { status } = await videos.status(id, signal);
      if (status === 'PUBLISHED') return 'published';
      if (status === 'FAILED') return 'failed';
      failures = 0;
    } catch (failure) {
      signal.throwIfAborted();
      if (failure instanceof ApiError && failure.code === 'VIDEO_1001') return 'gone';
      if (++failures === MAX_FAILED_POLLS) return 'unknown';
    }
  }
}
