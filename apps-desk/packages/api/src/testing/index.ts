// 화면 테스트가 쓰는 것: 가짜 서버(REST · 실시간 연결)와, 서버의 직렬화기로 찍어 낸 응답 · 메시지 견본.
// 앱 코드는 가져다 쓰지 않는다(`@desk/api/testing` 으로만 나간다).
import messages from './server-messages.json';
import responses from './server-responses.json';

export { createFakeServer, failure, FAKE_TICKET, json, success } from './fake-server';
export { createFakeHubServer, deskFrame, FAKE_STAFF_ID, LIVE_CALLS, MY_CALLS } from './fake-hub';

export type { FakeServer, RecordedRequest, Responder } from './fake-server';
export type { FakeHubConnection, FakeHubMode, FakeHubServer } from './fake-hub';

export const serverResponses = responses;
// 서버가 WebSocket 으로 보내는 메시지. 메시지 브로커가 실제로 쓰는 변환기로 찍었다.
export const serverMessages = messages;
