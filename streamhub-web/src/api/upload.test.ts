import { expect, test } from 'vitest';
import { viaProxy } from './endpoints';
import { md5, sendParts, type PutPart } from './upload';

const live = () => new AbortController().signal;
const urls = (n: number) => Array.from({ length: n }, (_, i) => `http://localhost:9000/b/k?partNumber=${i + 1}&X-Amz-Signature=s%2F`);

test('presigned URLs keep path and query, signature untouched', () => {
  expect(viaProxy('http://localhost:9000/streamhub/original/1/2?partNumber=1&X-Amz-Credential=a%2Fb'))
    .toBe('/storage/streamhub/original/1/2?partNumber=1&X-Amz-Credential=a%2Fb');
});

test('md5 matches the known digest and reports completion', async () => {
  const seen: number[] = [];
  expect(await md5(new Blob(['hello']), (r) => seen.push(r), live())).toBe('5d41402abc4b2a76b9719d911017c592');
  expect(seen.at(-1)).toBe(1);
});

test('parts are cut at partSize and ETags keep part order when parts finish out of order', async () => {
  const bodies: Record<string, string> = {};
  const put: PutPart = async (url, body, onSent) => {
    const part = new URL(url, 'http://x').searchParams.get('partNumber')!;
    bodies[part] = await body.text();
    await new Promise((resolve) => setTimeout(resolve, 20 - Number(part) * 4));
    onSent(body.size);
    return `"etag-${part}"`;
  };
  let ratio = 0;
  const etags = await sendParts(new Blob(['aaabbbcccd']), 3, urls(4), (r) => { ratio = r; }, live(), put);
  expect(bodies).toEqual({ 1: 'aaa', 2: 'bbb', 3: 'ccc', 4: 'd' });
  expect(etags).toEqual(['"etag-1"', '"etag-2"', '"etag-3"', '"etag-4"']);
  expect(ratio).toBe(1);
});

test('a part is retried; after three failures the upload fails and stops the other parts', async () => {
  let failures = 0;
  const flaky: PutPart = async () => {
    if (failures++ < 2) throw new Error('reset');
    return 'e';
  };
  expect(await sendParts(new Blob(['a']), 1, urls(1), () => {}, live(), flaky)).toEqual(['e']);

  let stopped = false;
  const broken: PutPart = (url, _body, _sent, signal) => new Promise((_, reject) => {
    if (url.includes('partNumber=1&')) reject(new Error('down'));
    else signal.addEventListener('abort', () => { stopped = true; reject(signal.reason); });
  });
  await expect(sendParts(new Blob(['ab']), 1, urls(2), () => {}, live(), broken)).rejects.toThrow('down');
  expect(stopped).toBe(true);
});

test('cancelling is not retried', async () => {
  const cancel = new AbortController();
  let attempts = 0;
  const put: PutPart = async () => {
    attempts++;
    cancel.abort();
    throw cancel.signal.reason;
  };
  await expect(sendParts(new Blob(['a']), 1, urls(1), () => {}, cancel.signal, put)).rejects.toThrow();
  expect(attempts).toBe(1);
});
