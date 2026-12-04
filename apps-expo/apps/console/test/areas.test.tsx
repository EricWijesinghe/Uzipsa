import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import type { AreaDistrict, ServiceAreas } from '@uzipsa/api';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import { AreasTab, addDistricts, areaRows, areasBody, moved } from '../src/screens/pricing-areas';
import { fail, mount, sent, t } from './harness';

jest.setTimeout(30_000);
jest.mock('expo-router', () => ({ useLocalSearchParams: () => ({}), router: { push: jest.fn(), replace: jest.fn() } }));

const d = (code: string, name: string, label = name, en = name): AreaDistrict => ({
  code,
  name,
  name_en: en,
  label,
  label_en: en,
});
const NAJU = d('46170', '나주시', '나주시', 'Naju-si');
const MOKPO = d('46110', '목포시', '목포시', 'Mokpo-si');
const NAM = d('29155', '남구', '광주 남구', 'Nam-gu, Gwangju');
const DATA: ServiceAreas = {
  items: [{ code: 'jeonnam-naju-si', name: '나주', name_en: null, sort: 0, active: true, districts: ['46170'] }],
  provinces: [
    { code: '46', name: '전라남도', name_en: 'Jeollanam-do', districts: [MOKPO, NAJU] },
    { code: '29', name: '광주광역시', name_en: 'Gwangju', districts: [NAM] },
    { code: '50', name: '제주특별자치도', name_en: 'Jeju', districts: [d('50110', '제주시')] },
  ],
};

describe('service area rows', () => {
  it('adds only districts not on the list, moves rows and builds the save body', () => {
    const rows = addDistricts(areaRows(DATA.items), [MOKPO, NAJU, NAM]);
    expect(rows.map((r) => r.name)).toEqual(['나주', '목포시', '광주 남구']);
    const up = moved(rows, 2, -1);
    expect(up.map((r) => r.name)).toEqual(['나주', '광주 남구', '목포시']);
    expect(moved(up, 0, -1)).toBe(up);
    expect(areasBody(up)).toEqual([
      { code: 'jeonnam-naju-si', district: null, name: '나주', name_en: null, active: true },
      { code: null, district: '29155', name: '광주 남구', name_en: 'Nam-gu, Gwangju', active: true },
      { code: null, district: '46110', name: '목포시', name_en: 'Mokpo-si', active: true },
    ]);
  });
});

describe('서비스 지역', () => {
  it('adds a whole province with one button and saves the ordered list', async () => {
    const { calls } = await mount(<AreasTab />, {
      'GET /v1/admin/service-areas': DATA,
      'PUT /v1/admin/service-areas': DATA,
    });
    expect(await screen.findByText(t('saHint'))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.press(screen.getByRole('button', { name: t('saAddAll', { province: '전라남도' }) }));
    await fireEvent.press(screen.getByRole('button', { name: t('saAddAll', { province: '광주광역시' }) }));
    expect(screen.getByText(t('saUnsaved'))).toBeTruthy();
    // 제주: its one district as a chip; tapping adds it, then nothing is left to add.
    await fireEvent.press(screen.getByRole('button', { name: '제주특별자치도' }));
    await fireEvent.press(screen.getByRole('button', { name: '제주시' }));
    expect(screen.getByText(t('saAllAdded'))).toBeTruthy();
    await fireEvent.changeText(screen.getAllByLabelText(t('saColName'))[0]!, '나주시');
    await fireEvent(screen.getByLabelText(`목포시 ${t('saColOn')}`), 'valueChange', false);
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/service-areas')).toHaveLength(1));
    const items = (sent(calls, 'PUT /v1/admin/service-areas')[0]?.body as { items: unknown[] }).items;
    expect(items).toEqual([
      { code: 'jeonnam-naju-si', district: null, name: '나주시', name_en: null, active: true },
      { code: null, district: '46110', name: '목포시', name_en: 'Mokpo-si', active: false },
      { code: null, district: '29155', name: '광주 남구', name_en: 'Nam-gu, Gwangju', active: true },
      { code: null, district: '50110', name: '제주시', name_en: '제주시', active: true },
    ]);
  });

  it('shows why the server refused the list', async () => {
    await mount(<AreasTab />, {
      'GET /v1/admin/service-areas': DATA,
      'PUT /v1/admin/service-areas': fail(400, 'invalid_service_area'),
    });
    await fireEvent.press(await screen.findByRole('button', { name: t('save') }));
    expect(await screen.findByText(t('err_invalid_service_area'))).toBeTruthy();
  });

  it('lets other staff read the list without editing it', async () => {
    await mount(<AreasTab />, { 'GET /v1/admin/service-areas': DATA }, 'staff');
    expect(await screen.findByDisplayValue('나주')).toBeTruthy();
    expect(screen.queryByRole('button', { name: t('save') })).toBeNull();
  });
});
