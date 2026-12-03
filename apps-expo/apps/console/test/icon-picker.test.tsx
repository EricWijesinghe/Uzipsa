// M14.1: the icon field of the service and service-group editors.

import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import { ICON_MAX_BYTES, IconPicker, PICKER_ICONS, iconProblem } from '../src/icon-picker';
import { mount, sent, t } from './harness';

let mockPicked: Blob = new Blob(['png'], { type: 'image/png' });
jest.mock('../src/files', () => ({ pickFile: async () => mockPicked, saveBlob: () => undefined }));

const decoded = (width: number, height: number) => {
  (globalThis as { createImageBitmap?: unknown }).createImageBitmap = async () => ({
    width,
    height,
    close: () => undefined,
  });
};

/** Links of every expo-image on screen (host props: `source` is a list of `{ uri }`). */
const imageUris = (): string[] => {
  const out: string[] = [];
  const walk = (n: unknown): void => {
    if (Array.isArray(n)) return n.forEach(walk);
    if (!n || typeof n !== 'object') return;
    const node = n as { props?: { source?: unknown }; children?: unknown };
    const src = node.props?.source;
    if (Array.isArray(src)) for (const x of src as { uri?: unknown }[]) if (typeof x?.uri === 'string') out.push(x.uri);
    walk(node.children);
  };
  walk(screen.toJSON());
  return out;
};

describe('icon picker', () => {
  it('refuses what the server would refuse, before uploading', () => {
    const ok = { type: 'image/png', size: 1000, width: 256, height: 256 };
    expect(iconProblem(ok)).toBeNull();
    expect(iconProblem({ ...ok, type: 'image/webp' })).toBeNull();
    expect(iconProblem({ ...ok, type: 'image/svg+xml' })).toBe('err_icon_wrong_type');
    expect(iconProblem({ ...ok, type: 'image/jpeg' })).toBe('err_icon_wrong_type');
    expect(iconProblem({ ...ok, size: ICON_MAX_BYTES + 1 })).toBe('err_icon_too_big');
    expect(iconProblem({ ...ok, height: 300 })).toBe('err_icon_not_square');
    expect(iconProblem({ ...ok, width: 100, height: 100 })).toBe('err_icon_too_small');
  });

  it('offers the customer art and leaves console art and animation frames out', () => {
    expect(PICKER_ICONS[0]).toMatch(/^(svc|group)_/);
    expect(PICKER_ICONS).toEqual(expect.arrayContaining(['svc_move', 'svc_window', 'group_resident_clean']));
    expect(PICKER_ICONS).not.toContain('c_bookings');
    expect(PICKER_ICONS).not.toContain('confirm_check_f00');
  });

  it('picks a bundled picture or the default', async () => {
    const onChange = jest.fn();
    await mount(<IconPicker value="" fallback="svc_kitchen" name="주방 청소" onChange={onChange} />, {});
    expect(screen.getByText('주방 청소')).toBeTruthy();
    expect(screen.getByLabelText(t('cgIconDefault')).props.accessibilityState).toEqual({ selected: true });
    fireEvent.press(screen.getByLabelText('svc_window'));
    expect(onChange).toHaveBeenLastCalledWith('svc_window');
  });

  it('uploads the office own square picture and previews it like the customer home', async () => {
    decoded(256, 256);
    mockPicked = new Blob(['png'], { type: 'image/png' });
    const onChange = jest.fn();
    const own = 'https://api.test/v1/files/0123456789abcdef0123456789abcdef.png?exp=1&sig=2';
    const { calls } = await mount(<IconPicker value="svc_move" name="이사 청소" onChange={onChange} />, {
      'POST /v1/uploads': { url: own },
    });
    fireEvent.press(screen.getByText(t('cgIconUpload')));
    await waitFor(() => expect(onChange).toHaveBeenLastCalledWith(own));
    expect(sent(calls, 'POST /v1/uploads')).toHaveLength(1);
  });

  it('says why a picture is refused and uploads nothing', async () => {
    decoded(300, 200);
    mockPicked = new Blob(['png'], { type: 'image/png' });
    const onChange = jest.fn();
    const { calls } = await mount(<IconPicker value="svc_move" name="이사 청소" onChange={onChange} />, {});
    fireEvent.press(screen.getByText(t('cgIconUpload')));
    expect(await screen.findByText(t('err_icon_not_square'))).toBeTruthy();
    expect(sent(calls, 'POST /v1/uploads')).toHaveLength(0);
    expect(onChange).not.toHaveBeenCalled();
  });

  it('shows an own picture by its link in the preview tile', async () => {
    const own = 'https://api.test/v1/files/0123456789abcdef0123456789abcdef.png';
    await mount(<IconPicker value={own} name="이사 청소" onChange={() => undefined} />, {});
    expect(imageUris()[0]).toBe(own);
    expect(screen.getByText(t('cgIconOwn'))).toBeTruthy();
  });
});
