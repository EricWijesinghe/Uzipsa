import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import { BookingSms } from '../src/screens/booking-sms';
import SmsScreen, { fillSample } from '../src/screens/sms';
import { fail, mount, sent, t } from './harness';

jest.setTimeout(30_000);
jest.mock('expo-router', () => ({ useLocalSearchParams: () => ({}), router: { push: jest.fn(), replace: jest.fn() } }));

describe('fillSample', () => {
  it('fills known values and leaves unknown ones as typed', () => {
    expect(fillSample('{팀장명} 팀장, {주소}', { 팀장명: '김팀장' })).toBe('김팀장 팀장, {주소}');
  });
});

describe('문자 문안', () => {
  const item = { kind: 'complete', title: '완료 인사', body: '{팀장명} 팀장입니다.', variables: ['팀장명', '업체명'] };

  it('previews as the text is typed and shows why the server refused it', async () => {
    const { calls } = await mount(<SmsScreen />, {
      'GET /v1/admin/sms-templates': {
        enabled: false,
        throttle_minutes: 15,
        items: [item],
        samples: { 팀장명: '김팀장' },
      },
      'PUT /v1/admin/sms-templates/complete': fail(400, 'literal_account'),
    });
    expect(await screen.findByText(t('smsOff'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText('김팀장 팀장입니다.')).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('ntBodyField')), '{팀장명}님 계좌 110222345678');
    expect(screen.getByText('김팀장님 계좌 110222345678')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('ntSave') }));
    expect(await screen.findByText(t('err_literal_account'))).toBeTruthy();
    expect(sent(calls, 'PUT /v1/admin/sms-templates/complete')[0]?.body).toEqual({
      title: '완료 인사',
      body: '{팀장명}님 계좌 110222345678',
    });
  });
});

describe('문자 보내기', () => {
  it('shows the live text before sending and lists what was sent', async () => {
    const { calls } = await mount(
      <BookingSms bookingId="b1" />,
      {
        'GET /v1/admin/bookings/b1/sms': {
          enabled: true,
          items: [{ id: 1, kind: 'clean_info', body: '이전 문자', status: 'failed', at: '2026-12-01T01:00:00Z' }],
        },
        'GET /v1/admin/bookings/b1/sms/visit_guide': { body: '김팀장 팀장입니다', throttled_until: null },
        'POST /v1/admin/bookings/b1/sms/visit_guide': { ok: true, id: 2 },
      },
      'staff_consultant',
    );
    expect(await screen.findByText('이전 문자')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText(new RegExp(t('smsStatusFailed')))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('smsKindVisitGuide') }));
    expect(await screen.findByText('김팀장 팀장입니다')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('smsSend') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/bookings/b1/sms/visit_guide')).toHaveLength(1));
  });

  it('stays hidden while texts are off and nothing was sent', async () => {
    await mount(<BookingSms bookingId="b2" />, { 'GET /v1/admin/bookings/b2/sms': { enabled: false, items: [] } });
    await waitFor(() => expect(screen.queryByText(t('smsLogTitle'))).toBeNull());
    expect(screen.queryByText(t('smsSendTitle'))).toBeNull();
  });
});
