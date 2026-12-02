import { describe, expect, it } from 'vitest';

import { ApiError } from '../http/api-error';

import { errorMessage, hasErrorCode } from './error-message';
import { ERROR_MESSAGES } from './messages';

function serverError(code: string, serverMessage = '서버가 준 문구입니다.'): ApiError {
  return new ApiError({ kind: 'server', message: 'x', status: 400, code, serverMessage });
}

describe('오류 문구', () => {
  it('아는 코드는 화면의 말투로 바꾼다', () => {
    expect(errorMessage(serverError('INVALID_CREDENTIALS'))).toBe(
      '이메일 또는 비밀번호가 맞지 않아요',
    );
    expect(errorMessage(serverError('USER_PENDING'))).toBe('관리자 승인을 기다리고 있어요');
  });

  it('입력 검증에 걸리면 겉 코드가 아니라 첫 항목의 문구를 보인다', () => {
    const error = new ApiError({
      kind: 'server',
      message: 'x',
      status: 400,
      code: 'INVALID_REQUEST',
      validationErrors: [
        { code: 'LOGIN_ID_INVALID_FORMAT', message: '서버 문구' },
        { code: 'NAME_REQUIRED', message: '서버 문구' },
      ],
    });

    expect(errorMessage(error)).toBe(ERROR_MESSAGES.LOGIN_ID_INVALID_FORMAT);
  });

  it('화면이 모르는 새 코드는 서버가 준 문구를 보인다. 그것도 없으면 두루 쓰는 문구다', () => {
    expect(errorMessage(serverError('BRAND_NEW_CODE', '새로 생긴 오류입니다.'))).toBe(
      '새로 생긴 오류입니다.',
    );
    expect(
      errorMessage(new ApiError({ kind: 'server', message: 'x', code: 'BRAND_NEW_CODE' })),
    ).toBe('요청을 처리하지 못했어요');
  });

  it('서버 코드가 없는 실패는 종류로 문구를 정한다', () => {
    expect(errorMessage(new ApiError({ kind: 'network', message: 'x' }))).toBe('연결하지 못했어요');
    expect(errorMessage(new ApiError({ kind: 'timeout', message: 'x' }))).toBe(
      '응답이 늦어요. 잠시 후 다시 해 주세요',
    );
    expect(errorMessage(new ApiError({ kind: 'invalid-response', message: 'x' }))).toBe(
      '받은 내용을 읽지 못했어요',
    );
    expect(errorMessage(new ApiError({ kind: 'signed-out', message: 'x' }))).toBe(
      '다시 로그인해 주세요',
    );
    expect(errorMessage(new ApiError({ kind: 'http', message: 'x', status: 502 }))).toBe(
      '요청을 처리하지 못했어요',
    );
  });

  it('ApiError 가 아닌 것은 두루 쓰는 문구다', () => {
    expect(errorMessage(new Error('boom'))).toBe('요청을 처리하지 못했어요');
    expect(errorMessage(undefined)).toBe('요청을 처리하지 못했어요');
  });

  it('문구는 마침표로 끝나지 않고 비어 있지 않다', () => {
    const texts = Object.values(ERROR_MESSAGES);

    expect(texts.filter((text) => text.trim() === '' || text.endsWith('.'))).toStrictEqual([]);
  });
});

describe('오류 코드 확인', () => {
  it('겉 코드와 검증 항목의 코드를 함께 본다', () => {
    const error = new ApiError({
      kind: 'server',
      message: 'x',
      code: 'INVALID_REQUEST',
      validationErrors: [{ code: 'NAME_REQUIRED', message: '' }],
    });

    expect(hasErrorCode(error, 'INVALID_REQUEST')).toBe(true);
    expect(hasErrorCode(error, 'PASSWORD_REQUIRED', 'NAME_REQUIRED')).toBe(true);
    expect(hasErrorCode(error, 'PASSWORD_REQUIRED')).toBe(false);
    expect(hasErrorCode(new Error('boom'), 'INVALID_REQUEST')).toBe(false);
  });
});
