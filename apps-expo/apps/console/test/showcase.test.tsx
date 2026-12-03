import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import type { FakeCall } from '@uzipsa/api/src/testing';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import { MAX_PHOTO_BYTES, ShowcaseSection } from '../src/screens/showcase';
import { fail, mount, sent, t } from './harness';

jest.setTimeout(30_000);

let mockPicked: Blob = new Blob(['jpg'], { type: 'image/jpeg' });
jest.mock('../src/files', () => ({ pickFile: async () => mockPicked, saveBlob: () => undefined }));

const PAIR = {
  id: 'p1',
  before: 'https://img.test/b.jpg',
  after: 'https://img.test/a.jpg',
  width: 1600,
  height: 900,
  caption_ko: '거실 청소 전후',
  caption_en: 'Living room',
  shown: false,
  created_at: '2026-12-03T00:00:00Z',
};

describe('웹사이트 전후 사진', () => {
  it('lists pairs, switches one on for the website and deletes after a confirm', async () => {
    const { calls } = await mount(<ShowcaseSection />, {
      'GET /v1/admin/showcase': [PAIR],
      'PUT /v1/admin/showcase/p1': { ok: true },
      'DELETE /v1/admin/showcase/p1': { ok: true },
    });
    expect(await screen.findByText('거실 청소 전후')).toBeTruthy();
    expect(screen.getByText(t('scNote'))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent(screen.getByLabelText(t('scShown')), 'valueChange', true);
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/showcase/p1')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/showcase/p1')[0]?.body).toEqual({
      caption_ko: '거실 청소 전후',
      caption_en: 'Living room',
      shown: true,
    });

    await fireEvent.press(screen.getByRole('button', { name: t('delete') }));
    await fireEvent.press(screen.getAllByRole('button', { name: t('delete') }).at(-1)!);
    await waitFor(() => expect(sent(calls, 'DELETE /v1/admin/showcase/p1')).toHaveLength(1));
  });

  it('adds a pair from two uploaded photos and shows the server reason when it refuses', async () => {
    let n = 0;
    const { calls } = await mount(<ShowcaseSection />, {
      'GET /v1/admin/showcase': [],
      'POST /v1/uploads': () => ({ body: { url: `https://img.test/u${++n}.jpg` } }),
      'POST /v1/admin/showcase': (c: FakeCall) =>
        (c.body as { caption_ko: string }).caption_ko === '비율 다름'
          ? fail(400, 'aspect_mismatch')()
          : { body: { id: 'p2' } },
    });
    expect(await screen.findByText(t('scEmpty'))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('scNew') }));
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    expect(await screen.findByText(t('scNeedBoth'))).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('scPickBefore') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/uploads')).toHaveLength(1));
    await fireEvent.press(screen.getByRole('button', { name: t('scPickAfter') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/uploads')).toHaveLength(2));
    await fireEvent.changeText(screen.getByLabelText(t('scCaptionKo')), '비율 다름');
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    expect(await screen.findByText(t('err_aspect_mismatch'))).toBeTruthy();

    await fireEvent.changeText(screen.getByLabelText(t('scCaptionKo')), ' 주방 ');
    await fireEvent.changeText(screen.getByLabelText(t('scCaptionEn')), 'Kitchen');
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/showcase')).toHaveLength(2));
    expect(sent(calls, 'POST /v1/admin/showcase')[1]?.body).toEqual({
      before_url: 'https://img.test/u1.jpg',
      after_url: 'https://img.test/u2.jpg',
      caption_ko: '주방',
      caption_en: 'Kitchen',
      shown: true,
    });
  });

  it('refuses a photo over 3 MB before uploading it', async () => {
    mockPicked = new Blob([new Uint8Array(MAX_PHOTO_BYTES + 1)], { type: 'image/jpeg' });
    const { calls } = await mount(<ShowcaseSection />, { 'GET /v1/admin/showcase': [] });
    await fireEvent.press(await screen.findByRole('button', { name: t('scNew') }));
    await fireEvent.press(screen.getByRole('button', { name: t('scPickBefore') }));
    expect(await screen.findByText(t('err_file_too_large'))).toBeTruthy();
    expect(sent(calls, 'POST /v1/uploads')).toHaveLength(0);
  });
});
