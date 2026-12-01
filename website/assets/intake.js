// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

// 기재사항 page (website/intake.html, M2.2). The link is /intake#<token>: the token stays in the fragment, which no
// request line, log or Referer carries, and goes to the server only in POST bodies to /v1/public/intake*. No account,
// no cookie, no storage, no other script; the page talks to nothing but the three public intake routes
// (website/tests/intake.test.mjs checks that). All text goes in with textContent.
var IntakePage = (function () {
  'use strict';

  var API = '/v1/public/intake';
  var TOKEN = /^[A-Za-z0-9_-]{43}$/;
  var DAYS = ['일', '월', '화', '수', '목', '금', '토'];
  var KST_MS = 9 * 3600 * 1000;
  // The .fade transition in intake.css: 360 ms, or 150 ms under reduced motion.
  var FADE_MS = 360;
  var QUIET_FADE_MS = 150;
  var ERRORS = {
    not_found: '링크를 찾을 수 없어요. 문자로 받은 주소를 다시 확인하거나 담당자에게 새 링크를 요청해 주세요.',
    intake_expired: '링크 사용 기간이 지났어요. 담당자에게 새 링크를 요청해 주세요.',
    intake_closed: '방문이 확정되어 이 페이지에서는 더 고칠 수 없어요. 바꿀 내용은 담당자에게 알려 주세요.',
    contract_changed: '계약서가 새로 바뀌었어요. 내용을 다시 확인하고 동의해 주세요.',
    contract_consent_required: '계약 내용에 동의해 주세요.',
    pipa_consent_required: '개인정보 수집·이용에 동의해 주세요.',
    invalid_address: '주소를 확인해 주세요.',
    invalid_area: '평수는 1에서 1000 사이 숫자로 적어 주세요.',
    invalid_date: '희망 날짜는 오늘 이후 1년 안으로 골라 주세요.',
    invalid_name: '입금자명은 50자까지 적을 수 있어요.',
    note_too_long: '주차 안내와 요청사항은 300자까지 적을 수 있어요.',
    invalid_entry_code: '공동현관 비밀번호는 50자까지 적을 수 있어요.',
    invalid_query: '검색어를 두 글자 이상 적어 주세요.',
    provider_not_configured: '지금은 주소 검색을 쓸 수 없어요. 도로명주소를 직접 적어 주세요.',
    provider_unreachable: '주소 검색이 잠시 응답하지 않아요. 잠시 뒤 다시 찾거나 직접 적어 주세요.',
    rate_limited: '요청이 너무 잦아요. 잠시 뒤 다시 시도해 주세요.',
    network: '연결이 불안정해요. 잠시 뒤 다시 시도해 주세요.',
    default: '저장하지 못했어요. 잠시 뒤 다시 시도해 주세요.',
  };

  function tokenFrom(hash) {
    var t = String(hash || '').replace(/^#/, '');
    return TOKEN.test(t) ? t : null;
  }

  function errorText(code) {
    return ERRORS[code] || ERRORS.default;
  }

  /** "예약번호 A123 · 12월 4일 (금) 오전 10시". */
  function summary(v) {
    var p = String(v.visit_date || '').split('-').map(Number);
    var line = '예약번호 ' + v.number;
    if (p.length !== 3 || p.some(isNaN)) return line;
    var day = DAYS[new Date(Date.UTC(p[0], p[1] - 1, p[2])).getUTCDay()];
    var h = Number(v.start_hour);
    var hour = h < 12 ? '오전 ' + h + '시' : '오후 ' + (h === 12 ? 12 : h - 12) + '시';
    return line + ' · ' + p[1] + '월 ' + p[2] + '일 (' + day + ') ' + hour;
  }

  /** Today in Korea as YYYY-MM-DD, the earliest preferred date the server takes. */
  function todayKst(now) {
    return new Date((now === undefined ? Date.now() : now) + KST_MS).toISOString().slice(0, 10);
  }

  /**
   * The submit body. Blank optional texts clear (""), the door code is sent only when typed (or "" to clear it), and the
   * juso codes only when the road address is still the one picked from the search.
   */
  function payload(token, f, view) {
    var picked = f.picked && f.picked.road_address === f.road_address ? f.picked : {};
    var area = String(f.area_pyeong || '').trim();
    return {
      token: token,
      road_address: f.road_address,
      detail: f.detail,
      zip_code: picked.zip_code || null,
      district_code: picked.district_code || null,
      legal_dong_code: picked.legal_dong_code || null,
      area_pyeong: area === '' ? null : Number(area),
      house_state: f.house_state || null,
      time_slot: f.time_slot || null,
      preferred_date: f.preferred_date || null,
      depositor_name: f.depositor_name,
      parking: f.parking,
      request: f.request,
      entry_code: f.entry_code ? f.entry_code : f.entry_clear ? '' : null,
      pipa_version: view.pipa_version,
      pipa_agreed: f.pipa_agreed === true,
      contract_id: view.contract ? view.contract.id : null,
      contract_agreed: view.contract ? f.contract_agreed === true : null,
    };
  }

  function post(path, body) {
    return fetch(API + path, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
      credentials: 'omit',
      cache: 'no-store',
    }).then(
      function (r) {
        return r
          .json()
          .catch(function () {
            return {};
          })
          .then(function (b) {
            return { status: r.status, body: b, code: b && b.error ? b.error.code : null };
          });
      },
      function () {
        return { status: 0, body: {}, code: 'network' };
      },
    );
  }

  function start(doc, win) {
    var $ = function (id) {
      return doc.getElementById(id);
    };
    var token = tokenFrom(win.location.hash);
    var form = $('form');
    var stateCard = $('state');
    var view = null;
    var picked = null;

    function quiet() {
      return !!(win.matchMedia && win.matchMedia('(prefers-reduced-motion: reduce)').matches);
    }

    function fadeMs() {
      return quiet() ? QUIET_FADE_MS : FADE_MS;
    }

    // Shows a hidden block faded out, then lets it fade in on the frame after: content glides, never pops.
    function reveal(el) {
      el.classList.add('out');
      el.hidden = false;
      win.requestAnimationFrame(function () {
        win.requestAnimationFrame(function () {
          el.classList.remove('out');
        });
      });
    }

    // Fades a block out and takes it out of the layout only once it is invisible.
    function conceal(el, then) {
      if (el.hidden) return then && then();
      el.classList.add('out');
      win.setTimeout(function () {
        if (el.classList.contains('out')) el.hidden = true;
        if (then) then();
      }, fadeMs());
    }

    // The old block leaves first, then the new one fades in where it stood, so nothing below jumps while either shows.
    function swap(hide, show, between) {
      conceal(hide, function () {
        if (between) between();
        reveal(show);
      });
    }

    function say(text) {
      stateCard.textContent = '';
      var p = doc.createElement('p');
      p.textContent = text;
      stateCard.appendChild(p);
    }

    function stop(code, v) {
      var text = (v ? summary(v) + '\n' : '') + errorText(code);
      swap(form.hidden ? stateCard : form, stateCard, function () {
        say(text);
      });
    }

    // The saved note and errors share a reserved slot under the button and crossfade there.
    function note(el, text) {
      if (text) {
        el.textContent = text;
        el.classList.remove('out');
        return;
      }
      el.classList.add('out');
      win.setTimeout(function () {
        if (el.classList.contains('out')) el.textContent = '';
      }, fadeMs());
    }

    function showError(code) {
      note($('saved'), '');
      note($('error'), errorText(code));
    }

    function radio(name, value) {
      doc.querySelectorAll('input[name="' + name + '"]').forEach(function (i) {
        i.checked = i.value === value;
      });
    }

    function checked(name) {
      var i = doc.querySelector('input[name="' + name + '"]:checked');
      return i ? i.value : null;
    }

    function fill(v) {
      view = v;
      picked = null;
      $('summary').textContent = summary(v);
      var a = v.address || {};
      $('road_address').value = a.road_address || '';
      $('detail').value = a.detail || '';
      $('area_pyeong').value = v.area_pyeong == null ? '' : String(v.area_pyeong);
      radio('house_state', v.house_state);
      radio('time_slot', v.time_slot);
      $('preferred_date').min = todayKst();
      $('preferred_date').value = v.preferred_date || '';
      $('depositor_name').value = v.depositor_name || '';
      $('parking').value = v.parking || '';
      $('request').value = v.request || '';
      $('entry_code').value = '';
      $('entry_code').placeholder = v.entry_code_set ? '저장되어 있어요 · 바꿀 때만 입력' : '';
      $('entry_clear').checked = false;
      // The row stays in place (disabled when nothing is stored), so saving a code never moves the form.
      $('entry_clear').disabled = !v.entry_code_set;
      showContract(v.contract, false);
    }

    function showContract(c, live) {
      var card = $('contract-card');
      var img = $('contract-image');
      $('contract_agreed').checked = false;
      if (c) {
        $('contract-title').textContent = c.title;
        $('contract-sheet').hidden = !c.image_url;
        if (c.image_url && img.getAttribute('src') !== c.image_url) {
          img.classList.remove('loaded');
          img.onload = function () {
            img.classList.add('loaded');
          };
          img.src = c.image_url;
        }
      }
      if (!live) {
        card.hidden = !c;
      } else if (c && card.hidden) {
        reveal(card);
        card.scrollIntoView({ behavior: quiet() ? 'auto' : 'smooth', block: 'center' });
      } else if (!c) {
        conceal(card);
      }
    }

    // The booking as the page sees it, or null after showing why the page cannot be used.
    function read() {
      return post('', { token: token }).then(function (r) {
        if (r.status !== 200) return stop(r.code || 'not_found') || null;
        if (!r.body.editable) return stop('intake_closed', r.body) || null;
        return r.body;
      });
    }

    function load() {
      read().then(function (v) {
        if (!v) return;
        fill(v);
        swap(stateCard, form);
      });
    }

    // A newer contract applies: only the contract changes, so nothing the customer typed is lost.
    function refreshContract() {
      read().then(function (v) {
        if (!v) return;
        view = Object.assign({}, view, { contract: v.contract });
        showContract(view.contract, true);
        showError('contract_changed');
      });
    }

    function closeSearch() {
      conceal($('search-pop'));
    }

    function search() {
      var q = $('q').value.trim();
      var list = $('results');
      var hint = $('search-note');
      var pop = $('search-pop');
      function open() {
        if (pop.hidden || pop.classList.contains('out')) reveal(pop);
      }
      function tell(text) {
        list.hidden = true;
        list.textContent = '';
        hint.textContent = text;
        hint.hidden = false;
        open();
      }
      if (q.length < 2) return tell(errorText('invalid_query'));
      $('search').disabled = true;
      post('/address-search', { token: token, q: q, page: 1 }).then(function (r) {
        $('search').disabled = false;
        if (r.status !== 200) return tell(errorText(r.code));
        var hits = r.body.results || [];
        if (hits.length === 0) return tell('검색 결과가 없어요. 다른 검색어로 찾거나 직접 적어 주세요.');
        list.textContent = '';
        hint.hidden = true;
        hits.forEach(function (h) {
          var li = doc.createElement('li');
          var b = doc.createElement('button');
          b.type = 'button';
          b.textContent = h.road_address + (h.building_name ? ' (' + h.building_name + ')' : '');
          var small = doc.createElement('small');
          small.textContent = [h.zip_code, h.jibun_address].filter(Boolean).join(' · ');
          b.appendChild(small);
          b.addEventListener('click', function () {
            picked = h;
            $('road_address').value = h.road_address;
            closeSearch();
            $('detail').focus();
          });
          li.appendChild(b);
          list.appendChild(li);
        });
        list.hidden = false;
        open();
      });
    }

    function fields() {
      return {
        picked: picked,
        road_address: $('road_address').value.trim(),
        detail: $('detail').value,
        area_pyeong: $('area_pyeong').value,
        house_state: checked('house_state'),
        time_slot: checked('time_slot'),
        preferred_date: $('preferred_date').value,
        depositor_name: $('depositor_name').value,
        parking: $('parking').value,
        request: $('request').value,
        entry_code: $('entry_code').value,
        entry_clear: $('entry_clear').checked,
        pipa_agreed: $('pipa_agreed').checked,
        contract_agreed: $('contract_agreed').checked,
      };
    }

    function save(ev) {
      ev.preventDefault();
      note($('error'), '');
      var f = fields();
      if (!f.road_address) return showError('invalid_address');
      if (!f.pipa_agreed) return showError('pipa_consent_required');
      if (view.contract && !f.contract_agreed) return showError('contract_consent_required');
      $('submit').disabled = true;
      post('/submit', payload(token, f, view)).then(function (r) {
        $('submit').disabled = false;
        if (r.status === 200) {
          fill(r.body);
          $('pipa_agreed').checked = false;
          note($('saved'), '저장했어요. 방문 팀이 배정되기 전까지 이 링크로 다시 고칠 수 있어요.');
          return;
        }
        if (r.code === 'intake_closed' || r.code === 'intake_expired' || r.status === 404) return stop(r.code || 'not_found');
        if (r.code === 'contract_changed') return refreshContract();
        showError(r.code);
      });
    }

    if (!token) return stop('not_found');
    $('search').addEventListener('click', search);
    $('q').addEventListener('keydown', function (e) {
      if (e.key === 'Enter') {
        e.preventDefault();
        search();
      }
    });
    // The floating results close on Escape and when focus or a tap lands outside the search.
    $('addr-search').addEventListener('keydown', function (e) {
      if (e.key === 'Escape') closeSearch();
    });
    ['focusin', 'pointerdown'].forEach(function (type) {
      doc.addEventListener(type, function (e) {
        if (!$('addr-search').contains(e.target)) closeSearch();
      });
    });
    $('entry_code').addEventListener('input', function () {
      if ($('entry_code').value) $('entry_clear').checked = false;
    });
    form.addEventListener('submit', save);
    load();
  }

  return { API: API, tokenFrom: tokenFrom, errorText: errorText, summary: summary, todayKst: todayKst, payload: payload, start: start };
})();

if (typeof document !== 'undefined') {
  document.addEventListener('DOMContentLoaded', function () {
    IntakePage.start(document, window);
  });
}
