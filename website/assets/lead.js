// consult.html: the public lead form (POST /v1/leads, M2.6). ?type=blind|internet|callback picks the kind and
// ?utm_source= is kept as the inflow source. Off on the server (feature.leads) the form says so instead of failing.
'use strict';

const ERRORS = {
  invalid_phone: '휴대폰 번호를 다시 확인해 주세요.',
  consent_required: '개인정보 수집·이용에 동의해 주세요.',
  invalid_area: '평수는 1에서 1000 사이 숫자로 적어 주세요.',
  invalid_date: '희망일을 다시 골라 주세요.',
  name_too_long: '이름은 40자까지 쓸 수 있어요.',
  address_too_long: '주소는 200자까지 쓸 수 있어요.',
  message_too_long: '요청 사항은 1000자까지 쓸 수 있어요.',
  rate_limited: '신청이 많아요. 잠시 뒤 다시 시도해 주세요.',
  not_found: '지금은 온라인 상담 신청을 받지 않아요. 고객센터로 연락해 주세요.',
};
const GENERIC = '신청을 보내지 못했어요. 잠시 뒤 다시 시도해 주세요.';
const KINDS = ['callback', 'blind', 'internet'];

/** The request body from the form's values; blank optional fields are left out. */
function leadBody(values, query) {
  const body = { kind: KINDS.includes(values.kind) ? values.kind : 'callback', phone: values.phone.trim(), consent: values.consent === true };
  for (const k of ['name', 'address', 'preferred_date', 'message']) if (values[k] && values[k].trim()) body[k] = values[k].trim();
  const area = Number.parseInt(values.area_pyeong, 10);
  if (Number.isFinite(area)) body.area_pyeong = area;
  const source = query.get('utm_source');
  if (source && source.trim()) body.source = source.trim().slice(0, 40);
  return body;
}

/** "약 21만 ~ 24만 원" style range from the estimate, or '' without one. */
function estimateLine(estimate) {
  if (!estimate || typeof estimate.low !== 'number' || typeof estimate.high !== 'number') return '';
  const won = (n) => n.toLocaleString('ko-KR');
  return `예상 금액: ${won(estimate.low)}원 ~ ${won(estimate.high)}원 (현장 확인 후 확정돼요)`;
}

function errorText(status, code) {
  if (status === 404) return ERRORS.not_found;
  if (status === 429) return ERRORS.rate_limited;
  return ERRORS[code] || GENERIC;
}

function start() {
  const form = document.getElementById('lead');
  if (!form) return;
  const query = new URLSearchParams(location.search);
  const type = query.get('type');
  if (KINDS.includes(type)) form.querySelector(`input[name="kind"][value="${type}"]`).checked = true;
  const msg = document.getElementById('msg');
  const send = document.getElementById('send');
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    msg.textContent = '';
    const data = new FormData(form);
    const values = Object.fromEntries(data.entries());
    values.consent = document.getElementById('consent').checked;
    if (!values.consent) return void (msg.textContent = ERRORS.consent_required);
    send.disabled = true;
    try {
      const r = await fetch('/v1/leads', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
        body: JSON.stringify(leadBody(values, query)),
      });
      const j = await r.json().catch(() => ({}));
      if (r.status !== 201) {
        msg.textContent = errorText(r.status, j && j.error && j.error.code);
        return;
      }
      const line = estimateLine(j.estimate);
      const est = document.getElementById('estimate');
      est.textContent = line;
      est.hidden = line === '';
      form.hidden = true;
      const done = document.getElementById('done');
      done.hidden = false;
      done.focus();
    } catch {
      msg.textContent = GENERIC;
    } finally {
      send.disabled = false;
    }
  });
}

if (typeof document !== 'undefined') start();
if (typeof module !== 'undefined') module.exports = { leadBody, estimateLine, errorText };
