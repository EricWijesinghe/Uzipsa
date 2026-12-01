-- Customer texts the office sends from a booking (M2.3). The wording lives in notify_templates, one Korean row per SMS
-- kind (title = the owner's label, body = the text in {변수} form), seeded with the CLEANUS and brain texts; the owner
-- edits them in the console. The push and inbox kinds keep their 120-character limit in code, so only the column check
-- widens, to the LMS size. A bank account never appears as digits in a body: only through {은행} {계좌번호} {예금주}, which
-- the server fills from a verified account at send time (SmsTemplates.java; the CI test reads the seeds below).
ALTER TABLE notify_templates DROP CONSTRAINT notify_templates_body_check;
ALTER TABLE notify_templates ADD CONSTRAINT notify_templates_body_check CHECK (char_length(body) BETWEEN 1 AND 1000);

INSERT INTO notify_templates (kind, locale, title, body) VALUES
('deposit_guide', 'ko', '예약금 안내', '[{업체명}] 예약금 안내

안녕하세요, {업체명}입니다.
청소 예약이 접수되었습니다.

▪ 예약금 {예약금}원

아래 계좌로 입금해 주세요.
{은행} {계좌번호} (예금주 {예금주})

문의사항은 이 번호로 연락 주세요.'),
('intake_request', 'ko', '청소 정보 작성 안내', '[{업체명}] 청소 정보 작성 안내

안녕하세요, {업체명}입니다.
청소 예약이 접수되었습니다. 감사합니다.

청소하실 주소와 날짜를 아래 링크에서 작성해 주세요.
작성이 완료되어야 일정이 확정됩니다.

{기재사항링크}'),
('visit_guide', 'ko', '청소 방문 안내', '[{업체명}] 청소 방문 안내

안녕하세요. {청소일시}에 청소할 {팀장명} 팀장입니다.
고객님께서 출입문(현관) 비밀번호를 이 번호로 문자 주시면 시간 맞춰 바로 작업을 시작할 수 있습니다.
방문 전에 다시 연락드리겠습니다.
문의사항은 이 번호로 연락 주세요.'),
('clean_info', 'ko', '담당 팀장 안내', '의뢰하신 입주 청소를 담당할 {팀장명} 팀장입니다.
만족스러운 청소 서비스 진행을 위해 몇 가지 안내 사항을 전달해 드립니다.

청소 범위와 청소 내용은 사전에 동의하신 계약서 내용에 따라 진행되며,
절차는 다음과 같습니다.

1. 고객님께서 문자로 출입문 비밀번호를 알려주시면 현장에 도착하여
   종료 시간 및 특이 사항을 안내해 드립니다.
2. 청소 완료 30분 전에 현장 검수를 위한 안내 문자 또는 전화를 드립니다.
3. 현장 검수 또는 사진 검수 완료 시, 잔금 결제 안내 문자를 드립니다.

고객님의 소중한 공간을 깨끗하게 만들기 위해 최선을 다하겠습니다.'),
('inspection_request', 'ko', '현장 검수 요청', '의뢰하신 입주 청소가 30분 후에 완료될 예정으로 현장 검수를 요청드립니다.
현장 검수가 불가능할 경우 청소 후 사진을 전송해 드립니다.'),
('balance_request', 'ko', '청소 완료 및 잔금 안내', '[{업체명}] 청소 완료 및 잔금 안내

안녕하세요, {업체명}입니다.
청소가 완료되었습니다.

▪ 잔금 {잔금}원
▪ 추가금 {추가금}원
▪ 합계 {총청구액}원

아래 계좌로 입금해 주세요.
{은행} {계좌번호} (예금주 {예금주})

이용해 주셔서 감사합니다.'),
('complete', 'ko', '청소 완료 인사', '오늘 입주 청소를 진행한 {팀장명} 팀장입니다.

입주청소 및 현장 검수가 완료되어 청소비 잔금을 입금 받았으므로
의뢰하신 입주 청소 계약이 완료되었음을 안내드립니다.

저희 팀이 최선을 다해 닦아 놓은 이 공간에서
대박 나시고 늘 행복하시길 팀원 모두가 기원합니다.
감사합니다.'),
('addon_promo', 'ko', '부가서비스 안내', '{업체명}입니다.
입주청소와 함께 진행하면 좋은 부가서비스를 안내드립니다.
예약번호 {예약번호}로 이 번호에 문의해 주시면 자세히 안내해 드립니다.')
ON CONFLICT (kind, locale) DO NOTHING;

-- What was sent, as sent: one row per office text, written with its outbox row (the outbox deletes a row once it is
-- delivered, so this is the lasting record). The account number in rendered_body is masked to its last four digits;
-- account_snapshot keeps which verified account was used. user_id is the recipient: the 15-minute throttle and the
-- erasure of a deleted customer's texts key on it.
CREATE TABLE sms_sends (
    id               BIGSERIAL PRIMARY KEY,
    booking_id       UUID NOT NULL REFERENCES bookings (id) ON DELETE CASCADE,
    user_id          UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    kind             TEXT NOT NULL,
    rendered_body    TEXT NOT NULL,
    account_snapshot JSONB,
    outbox_id        BIGINT,
    sent_by          UUID,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- Set when Solapi took the text; the outbox row is gone by then, so the log alone tells sent from failed.
    delivered_at     TIMESTAMPTZ
);
CREATE INDEX sms_sends_booking_idx ON sms_sends (booking_id, created_at);
CREATE INDEX sms_sends_recipient_idx ON sms_sends (user_id, kind, created_at);
CREATE INDEX sms_sends_outbox_idx ON sms_sends (outbox_id) WHERE outbox_id IS NOT NULL;
