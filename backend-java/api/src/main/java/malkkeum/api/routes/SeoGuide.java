package malkkeum.api.routes;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Per-service guide text for the keyword pages: an intro with the phrases people search (가격, 비용, 업체 / price, Korea)
 * and the questions they ask, answered from what each service really does. Each row: code, intro, then question and
 * answer pairs. The Korean table is the Rust server's too (seo_guide.rs); SeoPagesTest checks they match.
 */
final class SeoGuide {
    private SeoGuide() {}

    static final String[][] KO = {
        {"move_in", "아파트 입주청소, 신축 입주청소, 빌라·원룸 입주청소까지 새 집에 들어가기 전 빈집을 구석구석 청소해요. 입주청소 가격은 평수와 집 상태에 따라 달라서, 상담에서 집 정보를 확인하고 입주청소 비용을 안내해요.",
            "입주청소는 언제 하는 게 좋나요?", "잔금을 치르고 이삿짐이 들어오기 전, 집이 비어 있을 때가 가장 좋아요. 원하는 날짜로 상담을 요청하면 가능한 방문 일정을 안내해요.",
            "입주청소 비용은 평수에 따라 달라지나요?", "네. 평수와 방·화장실 개수, 집 상태에 따라 달라져요. 상담에서 집 정보를 확인한 뒤 금액을 안내하고, 안내받은 금액을 결제하면 예약이 확정돼요.",
            "입주청소와 이사청소는 어떻게 다른가요?", "입주청소는 새로 들어갈 집을, 이사청소는 짐을 뺀 뒤 살던 집을 청소해요. 둘 다 빈집에서 하고, 상담에서 집 상태를 보고 금액을 정해요."},
        {"move_out", "이사 나가는 집, 짐을 뺀 빈집을 청소하는 이사청소예요. 아파트 이사청소도 원룸 이사청소도 상담에서 집 크기와 상태를 확인하고 이사청소 비용과 방문 일정을 안내해요.",
            "이사청소 비용은 어떻게 정해지나요?", "집 크기와 방·화장실 개수, 오염 정도를 보고 상담에서 정해요. 결제 전에 금액을 먼저 안내해요.",
            "이사 당일에도 청소할 수 있나요?", "짐이 모두 빠진 뒤 일정이 맞으면 가능해요. 상담에서 이삿짐이 나가는 시간을 알려 주시면 방문 시간을 맞춰 안내해요.",
            "원룸이나 오피스텔 이사청소도 되나요?", "네. 원룸, 오피스텔, 빌라, 아파트 모두 상담으로 맡길 수 있어요."},
        {"studio", "자취방, 작은 오피스텔처럼 방 하나인 집을 꼼꼼하게 청소하는 원룸청소예요. 원룸 청소 업체를 찾을 때 가격과 방문 일정을 상담으로 먼저 확인할 수 있어요.",
            "원룸청소는 어떤 집에 맞나요?", "방 하나와 화장실 하나인 원룸, 자취방, 작은 오피스텔에 맞아요. 집이 더 크면 집 전체 청소나 입주·이사청소로 상담해 드려요.",
            "살고 있는 원룸도 청소하나요?", "네. 짐이 있는 원룸도 맡길 수 있어요. 빈집이라면 이사청소로도 상담할 수 있어요."},
        {"whole_home", "살고 있는 집을 한 번에 청소하는 거주청소예요. 집청소 업체나 청소대행을 찾을 때, 상담으로 집 크기와 상태를 확인하고 금액과 방문 일정을 안내해요.",
            "거주청소와 입주청소는 어떻게 다른가요?", "거주청소는 가구와 짐이 있는 살고 있는 집을, 입주청소는 비어 있는 집을 청소해요. 집 상태가 다르니 상담에서 확인하고 금액을 정해요.",
            "어떤 집을 맡길 수 있나요?", "아파트, 빌라, 주택, 오피스텔 모두 상담으로 맡길 수 있어요."},
        {"bathroom", "화장실 청소, 욕실 청소만 따로 맡기는 부분 청소예요. 물때와 얼룩이 쌓이기 쉬운 세면대, 변기, 수전, 선반과 바닥을 집중해서 청소해요.",
            "화장실이 두 개면 어떻게 하나요?", "화장실 개수를 골라 상담을 신청하면 개수에 맞춰 금액을 안내해요.",
            "화장실 청소만 맡겨도 되나요?", "네. 화장실(욕실) 청소만 따로 신청할 수 있어요."},
        {"kitchen", "싱크대, 가스레인지, 후드 겉면, 상판처럼 기름때가 쌓이는 곳을 집중해서 청소하는 주방청소예요. 주방 청소 업체를 찾을 때 상담으로 금액과 방문 일정을 먼저 확인하세요.",
            "주방청소는 어디까지 하나요?", "싱크대, 가스레인지, 후드 겉면, 상판을 중심으로 청소해요. 그 밖에 필요한 곳은 상담에서 말씀해 주세요.",
            "주방 청소만 맡겨도 되나요?", "네. 주방청소만 따로 신청할 수 있어요."},
        {"window", "창문 안팎을 창 크기별 개수대로 청소하는 창문청소예요. 거실 창, 방 창처럼 창 크기와 개수를 골라 상담을 신청하면 유리창 청소 금액과 방문 일정을 안내해요.",
            "창문청소 금액은 어떻게 정해지나요?", "창 크기와 개수에 따라 정해져요. 상담에서 창 상태를 확인하고 금액을 안내해요.",
            "창문 안쪽과 바깥쪽 모두 청소하나요?", "네. 창문 안팎을 함께 청소해요."},
        {"mattress", "매트리스 청소 업체를 찾는다면, 전문 장비로 먼지와 진드기, 얼룩을 흡입하고 스팀으로 살균하는 매트리스청소를 상담으로 맡겨 보세요. 침대 매트리스 진드기 청소가 필요할 때 집으로 방문해요.",
            "매트리스 진드기도 청소되나요?", "전문 장비로 먼지와 진드기를 흡입하고 스팀으로 살균 세척해요.",
            "매트리스청소는 집으로 방문하나요?", "네. 전문 팀이 장비를 가지고 집으로 방문해 청소해요."},
        {"aircon", "벽걸이, 스탠드, 2in1, 천장형(시스템) 에어컨을 분해해서 열교환기, 송풍팬, 필터를 고압 세척하고 살균하는 에어컨청소예요. 에어컨 청소 비용은 에어컨 종류와 대수에 따라 달라서 상담에서 안내해요.",
            "에어컨 청소 비용은 어떻게 달라지나요?", "벽걸이, 스탠드, 2in1, 천장형 같은 에어컨 종류와 대수에 따라 달라져요. 상담에서 확인한 뒤 금액을 안내해요.",
            "에어컨 분해 청소를 하나요?", "네. 분해한 뒤 열교환기, 송풍팬, 필터를 고압 세척하고 살균으로 마무리해요.",
            "에어컨 청소는 언제 하는 게 좋나요?", "여름이 오기 전이나 바람에서 냄새가 날 때가 좋아요. 여름에는 예약이 몰리니 일찍 상담을 신청하세요."},
        {"sofa", "패브릭 소파 청소, 소파 얼룩 제거가 필요할 때 소재에 맞는 세제로 오염을 분해하고 습식 추출 방식으로 세척하는 소파청소예요. 1~2인, 3인, 4인 이상, L자형 소파를 상담으로 맡길 수 있어요.",
            "소파 크기에 따라 금액이 다른가요?", "네. 1~2인, 3인, 4인 이상, L자형처럼 소파 크기에 따라 달라져요. 상담에서 소재와 오염을 확인하고 금액을 안내해요.",
            "소파 얼룩도 지워지나요?", "소재에 맞는 세제로 오염을 분해하고 습식 추출 방식으로 세척해요. 오래된 얼룩은 상태에 따라 다를 수 있어 상담에서 먼저 확인해요."},
        {"disinfection", "바퀴벌레 같은 해충 방역, 진드기·빈대 방역, 집 소독, 새집증후군까지 필요한 방역과 소독을 골라 상담을 신청하세요. 방역 업체를 찾을 때 집 상태를 먼저 확인하고 금액과 방문 일정을 안내해요.",
            "어떤 방역을 맡길 수 있나요?", "해충 방역, 진드기·빈대 방역, 소독, 새집증후군 중에서 필요한 것을 골라 신청할 수 있어요.",
            "새집증후군은 언제 하는 게 좋나요?", "새로 지은 집이나 인테리어 공사를 마친 집에 들어가기 전이 좋아요. 입주청소와 함께 상담할 수 있어요."},
    };

    static final String[][] EN = {
        {"move_in", "Move-in cleaning for apartments, villas and studios in Korea: the empty home cleaned top to bottom before you move in. The price depends on the size and state of the home, so we confirm it in a short consultation.",
            "When should I book move-in cleaning?", "Once the home is empty and before your furniture arrives. Ask for a consultation with your date and we tell you the visit times we can offer.",
            "What is the difference between move-in and move-out cleaning?", "Move-in cleaning is for the home you are moving into; move-out cleaning is for the home you are leaving, after your things are out. Both are done in an empty home."},
        {"move_out", "Move-out cleaning for the apartment or studio you are leaving in Korea, once your things are out. We check the size and state of the home and confirm the price and visit time first.",
            "Can you clean on moving day?", "Yes, once everything is out and the schedule allows. Tell us when the movers leave and we suggest a visit time.",
            "Do you clean studios and officetels?", "Yes: studios, officetels, villas and apartments."},
        {"studio", "Studio cleaning for one-room homes and small officetels in Korea, cleaned thoroughly. A good fit for students and people living alone.",
            "Which homes is studio cleaning for?", "One room and one bathroom: studios and small officetels. For a larger home we suggest whole-home or move-in cleaning.",
            "Do you clean a studio I still live in?", "Yes. For an empty studio, move-out cleaning fits too."},
        {"whole_home", "Whole-home cleaning for the apartment or house you live in, furniture and all: the whole home cleaned in one go.",
            "How is it different from move-in cleaning?", "Whole-home cleaning is for a lived-in home with furniture; move-in cleaning is for an empty home.",
            "Which homes can I book?", "Apartments, villas, houses and officetels."},
        {"bathroom", "Bathroom cleaning on its own: basin, toilet, taps, shelves and floor, where limescale and stains build up.",
            "I have two bathrooms. How does that work?", "Choose the number of bathrooms when you ask for a consultation and the price follows that number.",
            "Can I book only the bathroom?", "Yes, bathroom cleaning can be booked on its own."},
        {"kitchen", "Kitchen cleaning focused on where grease builds up: sink, stove, hood exterior and counters.",
            "What does kitchen cleaning cover?", "Mainly the sink, stove, hood exterior and counters. Tell us in the consultation if anything else needs attention.",
            "Can I book only the kitchen?", "Yes, kitchen cleaning can be booked on its own."},
        {"window", "Window cleaning inside and out, priced by window size and number.",
            "How is the price set?", "By the size and number of windows; we confirm it in the consultation.",
            "Do you clean inside and outside?", "Yes, the inside and outside of each window."},
        {"mattress", "Mattress cleaning at home: professional equipment extracts dust, dust mites and stains, then the mattress is steam sanitised.",
            "Does it remove dust mites?", "We extract dust and dust mites with professional equipment and finish with steam sanitising.",
            "Do you come to my home?", "Yes, our team brings the equipment and cleans the mattress at your home."},
        {"aircon", "Aircon cleaning for wall-mounted, standing, 2-in-1 and ceiling (system) air conditioners: we take the unit apart, pressure-wash the coil, fan and filter, and sanitise it.",
            "What changes the price of aircon cleaning?", "The type of air conditioner (wall-mounted, standing, 2-in-1 or ceiling) and how many units; we confirm the price in the consultation.",
            "Do you take the air conditioner apart?", "Yes. We disassemble it, pressure-wash the coil, fan and filter, and finish with sanitising."},
        {"sofa", "Sofa cleaning for fabric sofas: a cleaner matched to the fabric breaks down dirt, then wet extraction lifts it out. 1-2 seat, 3 seat, 4 seat or larger, and L-shaped sofas.",
            "Does the price depend on the sofa size?", "Yes: 1-2 seat, 3 seat, 4 seat or larger, and L-shaped sofas are priced differently. We check the fabric and stains in the consultation.",
            "Can stains be removed?", "We break down dirt with a fabric-matched cleaner and lift it out by wet extraction. Old stains vary, so we check them first."},
        {"disinfection", "Pest control and disinfection at home in Korea: insects such as cockroaches, dust mites and bed bugs, disinfection, and new-home (sick building) treatment.",
            "What can I book?", "Pest control, dust mite and bed bug treatment, disinfection and new-home syndrome treatment: choose what you need.",
            "When is new-home treatment best?", "Before you move into a newly built or newly renovated home. You can ask about it together with move-in cleaning."},
    };

    /** The row of one service, or null when it has no guide. */
    static String[] row(String[][] table, String code) {
        return Arrays.stream(table).filter(g -> g[0].equals(code)).findFirst().orElse(null);
    }

    /** The intro of one service, or an empty string. */
    static String intro(String[][] table, String code) {
        String[] g = row(table, code);
        return g == null ? "" : g[1];
    }

    /** The questions and answers of one service, in order (none without a guide). */
    static List<String[]> faq(String[][] table, String code) {
        String[] g = row(table, code);
        List<String[]> out = new ArrayList<>();
        if (g != null) for (int i = 2; i + 1 < g.length; i += 2) out.add(new String[] {g[i], g[i + 1]});
        return out;
    }
}
