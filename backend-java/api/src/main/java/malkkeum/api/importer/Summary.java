package malkkeum.api.importer;

import java.util.List;
import java.util.Map;

/** The dry-run report as short Korean lines for the developer and the owner (not part of the approved hash). */
final class Summary {
    private Summary() {}

    @SuppressWarnings("unchecked")
    static String korean(Object reportObj) {
        Map<String, Object> r = (Map<String, Object>) reportObj;
        StringBuilder sb = new StringBuilder();
        sb.append("원본: ").append(r.get("source")).append(" (덤프 sha256 ").append(String.valueOf(r.get("dump_sha256")), 0, 12).append("…)\n");
        ((Map<String, Object>) r.get("entities")).forEach((name, v) -> {
            Map<String, Object> e = (Map<String, Object>) v;
            sb.append("· ").append(name).append(": 원본 ").append(e.get("source_rows")).append("건 → 새로 ").append(e.get("new")).append(", 기존과 합침 ").append(e.get("joined"))
                    .append(", 바뀜 ").append(e.get("changed")).append(", 그대로 ").append(e.get("unchanged")).append(", 제외 ").append(e.get("dropped"))
                    .append(", 원본에서 사라짐 ").append(e.get("tombstoned")).append(Boolean.TRUE.equals(e.get("balanced")) ? " (수 맞음)" : " (수 안 맞음!)").append('\n');
        });
        Map<String, Object> staff = (Map<String, Object>) r.get("staff");
        if (staff != null) {
            sb.append("· 상담사 계정 ").append(staff.get("counselor_users")).append("개 중 같은 이름의 직원과 연결 ").append(staff.get("linked"))
                    .append(", 연결 안 됨 ").append(staff.get("not_linked")).append(" (계정은 새로 만들지 않아요)\n");
        }
        Map<String, Object> wallets = (Map<String, Object>) r.get("wallets");
        if (wallets != null) {
            sb.append("· 작업자 지갑 ").append(wallets.get("wallets")).append("개 중 잔액·대기 출금 남음 ").append(wallets.get("open")).append("개 (잔액 합계 ")
                    .append(wallets.get("balance_total")).append("원, 대기 출금 ").append(wallets.get("pending_amount")).append("원), 거래 내역과 안 맞음 ")
                    .append(wallets.get("ledger_mismatches")).append("개, 거절됐는데 환불 안 된 지갑 ").append(wallets.get("rejected_not_refunded"))
                    .append("개. 자동으로 지급하지 않아요: 옛 시스템에서 모두 정리해 주세요").append('\n');
        }
        Map<String, Object> users = (Map<String, Object>) r.get("users");
        sb.append("· 고객: 전화번호 ").append(users.get("distinct_phones")).append("개 중 기존 ").append(users.get("existing")).append(", 새로 ")
                .append(users.get("new")).append('\n');
        Map<String, Object> brands = (Map<String, Object>) r.get("brands");
        if (brands != null) {
            sb.append("· 브랜드: ").append(brands.get("wanted")).append("개 중 기존 ").append(brands.get("existing")).append(", 새로 ").append(brands.get("new")).append('\n');
        }
        Map<String, Object> later = (Map<String, Object>) r.get("later");
        if (later != null) {
            sb.append("· 나중에 할 일: 검수 사인 이미지 ").append(later.get("inspection_sign_files_waiting_for_r2")).append("건과 계약서 파일 ")
                    .append(later.get("contract_files_waiting_for_r2")).append("건은 R2 열람 권한을 받은 뒤 복사 (지금은 목록만), 진행 중인 하청 ")
                    .append(later.get("subcontracts_in_flight_kept_in_cleanus")).append("건은 CLEANUS에서 끝까지 진행, 사무실 직원 ")
                    .append(later.get("office_members_to_invite")).append("명은 콘솔에서 따로 초대 (팀장은 전화번호 인증으로 팀 앱에 들어와요)\n");
        }
        ((Map<String, Object>) r.get("money_by_month")).forEach((month, v) -> {
            Map<String, Object> m = (Map<String, Object>) v;
            sb.append("· ").append(month).append(": 예약 ").append(m.get("bookings")).append("건, 견적 ").append(m.get("quote")).append("원, 예약금 ")
                    .append(m.get("deposit")).append("원, 추가금 ").append(m.get("extra")).append("원, 받은 돈(취소 제외) ").append(m.getOrDefault("paid", 0L))
                    .append("원, 취소 ").append(m.getOrDefault("cancelled", 0L)).append("건\n");
        });
        for (Object t : (List<Object>) r.get("tables")) {
            Map<String, Object> m = (Map<String, Object>) t;
            if ("mapped".equals(m.get("status"))) continue;
            String what = switch (String.valueOf(m.get("status"))) {
                case "pending_target" -> "대기(새 표 " + m.get("target") + " 준비 뒤 이관, 임시 보관 " + m.get("staged") + "건)";
                case "missing_in_dump" -> "덤프에 없음";
                default -> "이관 안 함(승인 필요" + (m.get("target") == null ? "" : ": " + m.get("target")) + ")";
            };
            sb.append("· 표 ").append(m.get("table")).append(' ').append(m.get("rows")).append("건: ").append(what).append('\n');
        }
        if (!((Map<?, ?>) r.get("flagged")).isEmpty()) sb.append("· 확인 필요: ").append(r.get("flagged")).append('\n');
        if (!((Map<?, ?>) r.get("unmapped")).isEmpty()) sb.append("· 모르는 값: ").append(r.get("unmapped")).append('\n');
        List<Object> blocking = (List<Object>) r.get("blocking");
        sb.append(blocking.isEmpty() ? "승인할 수 있어요. 승인은 이 보고서의 해시로만 돼요." : "승인할 수 없어요: " + blocking);
        return sb.toString();
    }
}
