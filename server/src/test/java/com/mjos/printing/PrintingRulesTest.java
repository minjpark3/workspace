package com.mjos.printing;

import com.mjos.core.BusinessException;
import com.mjos.core.Notifier;
import com.mjos.core.home.Area;
import com.mjos.core.home.HomeService;
import com.mjos.core.home.Task;
import com.mjos.printing.CatalogService.FilamentForm;
import com.mjos.printing.CatalogService.PartForm;
import com.mjos.printing.CatalogService.ProductForm;
import com.mjos.printing.OrderService.NewItem;
import com.mjos.printing.OrderService.NewOrder;
import com.mjos.printing.OrderService.Stage;
import com.mjos.printing.StockService.ItemType;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.*;

/** docs/features/01-orders-inventory.md 의 규칙을 하나씩 확인한다. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureEmbeddedDatabase(provider = AutoConfigureEmbeddedDatabase.DatabaseProvider.ZONKY,
        refresh = AutoConfigureEmbeddedDatabase.RefreshMode.AFTER_EACH_TEST_METHOD)
class PrintingRulesTest {

    @Autowired CatalogService catalog;
    @Autowired StockService stock;
    @Autowired OrderService orders;
    @Autowired PrintService print;
    @Autowired HomeService home;
    @Autowired JdbcClient jdbc;
    @MockitoBean Notifier notifier;

    long brown, white, black, sw, ring, box, clicker, keyring;

    @BeforeEach
    void seed() {
        brown = catalog.createFilament(new FilamentForm("PLA", "갈색", "#8a5a33", 2, 3, 420));
        white = catalog.createFilament(new FilamentForm("PLA", "흰색", "#f4f4f2", 1, 2, 0));
        black = catalog.createFilament(new FilamentForm("PETG", "검정", "#1d1d1f", 1, 1, 0));
        sw = catalog.createPart(new PartForm("클리커 스위치", 20, 30));
        ring = catalog.createPart(new PartForm("키링 고리", 10, 50));
        box = catalog.createPart(new PartForm("포장 박스 S", 5, 40));
        clicker = catalog.createProduct(new ProductForm("붕어빵 클리커", 12000, 18, Map.of(sw, 1, ring, 1, box, 1)));
        keyring = catalog.createProduct(new ProductForm("이름 각인 키링", 9000, 9, Map.of(ring, 1, box, 1)));
    }

    NewOrder order(String channel, long product, int qty, Long... colors) {
        return new NewOrder(channel, "@hana", LocalDate.now().plusDays(3), List.of(new NewItem(product, qty, List.of(colors), "HANA")));
    }

    long itemOf(OrderService.Order o) {
        return o.items().get(0).id();
    }

    @Nested
    class 재료와_상품 {
        @Test
        void 필라멘트는_새스풀과_쓰는중_g로_보인다() {
            var f = stock.filament(brown);
            assertThat(f.spools()).isEqualTo(3);
            assertThat(f.openG()).isEqualTo(420);
            assertThat(f.name()).isEqualTo("PLA 갈색");
        }

        @Test
        void 같은_이름은_중복_등록할_수_없고_숨기면_다시_쓸_수_있다() {
            assertThatThrownBy(() -> catalog.createFilament(new FilamentForm("PLA", "갈색", null, 1, 0, 0)))
                    .hasMessageContaining("같은 이름");
            catalog.hide("filament", brown);
            assertThat(stock.filaments()).noneMatch(f -> f.id() == brown);
            catalog.createFilament(new FilamentForm("PLA", "갈색", null, 1, 0, 0));
        }

        @Test
        void 주문_금액은_주문_시점_가격으로_고정된다() {
            var o = orders.create(order("dm", clicker, 2, brown));
            catalog.updateProduct(clicker, new ProductForm("붕어빵 클리커", 15000, 18, Map.of(sw, 1)));
            assertThat(orders.get(o.id()).total()).isEqualTo(24000);
        }
    }

    @Nested
    class 주문 {
        @Test
        void DM_지인은_입금_대기_스토어는_바로_접수() {
            assertThat(orders.create(order("dm", clicker, 1, brown)).stage()).isEqualTo(Stage.AWAITING_PAYMENT);
            assertThat(orders.create(order("friend", clicker, 1, brown)).stage()).isEqualTo(Stage.AWAITING_PAYMENT);
            assertThat(orders.create(order("smartstore", clicker, 1, brown)).stage()).isEqualTo(Stage.RECEIVED);
            assertThat(orders.create(order("idus", clicker, 1, brown)).stage()).isEqualTo(Stage.RECEIVED);
        }

        @Test
        void 색은_1개에서_16개까지() {
            assertThatThrownBy(() -> orders.create(order("dm", clicker, 1))).hasMessageContaining("색을 1개 이상");
            List<Long> many = LongStream.range(0, 17).mapToObj(i -> catalog.createFilament(new FilamentForm("PLA", "색" + i, null, 0, 0, 0))).toList();
            assertThatThrownBy(() -> orders.create(order("dm", clicker, 1, many.toArray(Long[]::new)))).hasMessageContaining("최대 16");
        }

        @Test
        void 입금_확인은_한_번만() {
            var o = orders.create(order("dm", clicker, 1, brown));
            assertThat(orders.confirmPayment(o.id()).stage()).isEqualTo(Stage.RECEIVED);
            assertThatThrownBy(() -> orders.confirmPayment(o.id())).isInstanceOf(BusinessException.class);
        }

        @Test
        void 발송은_제작이_끝난_뒤_송장과_함께() {
            var o = orders.create(order("smartstore", clicker, 1, brown));
            assertThatThrownBy(() -> orders.ship(o.id(), "CJ대한통운", "123")).hasMessageContaining("제작이 끝난");
            var job = print.start("P1S", List.of(itemOf(o)), Map.of(brown, 20));
            print.complete(job.id());
            assertThatThrownBy(() -> orders.ship(o.id(), "CJ대한통운", " ")).hasMessageContaining("송장");
            assertThat(orders.ship(o.id(), "CJ대한통운", "6123 4512").stage()).isEqualTo(Stage.SHIPPED);
        }

        @Test
        void 검색과_필터() {
            orders.create(order("dm", clicker, 1, brown));
            orders.create(new NewOrder("smartstore", "김민수", null, List.of(new NewItem(keyring, 1, List.of(white), null))));
            assertThat(orders.list("pay", null)).hasSize(1);
            assertThat(orders.list("make", null)).hasSize(1);
            assertThat(orders.list("open", "민수")).hasSize(1);
            assertThat(orders.list("open", "키링")).hasSize(1);
            assertThat(orders.recentCustomers(6)).extracting(OrderService.Customer::customer).containsExactly("김민수", "@hana");
        }
    }

    @Nested
    class 출력 {
        @Test
        void 완료하면_입력한_색별_g와_부자재가_빠지고_품목이_완성된다() {
            var o = orders.create(order("smartstore", clicker, 10, brown));
            long before = stock.filament(brown).totalG();
            var job = print.start("P1S", List.of(itemOf(o)), Map.of(brown, 150));
            assertThat(orders.get(o.id()).stage()).isEqualTo(Stage.MAKING);
            print.complete(job.id());
            assertThat(stock.filament(brown).totalG()).isEqualTo(before - 150);
            assertThat(stock.part(sw).qty()).isEqualTo(20);
            assertThat(stock.part(box).qty()).isEqualTo(30);
            assertThat(orders.get(o.id()).stage()).isEqualTo(Stage.MADE);
        }

        @Test
        void 여러_색_품목은_색마다_따로_빠진다() {
            var o = orders.create(order("smartstore", keyring, 2, white, black));
            var job = print.start("A1", List.of(itemOf(o)), Map.of(white, 12, black, 7));
            print.complete(job.id());
            assertThat(stock.filament(white).totalG()).isEqualTo(2000 - 12);
            assertThat(stock.filament(black).totalG()).isEqualTo(1000 - 7);
        }

        @Test
        void 실패하면_멈춘_지점만큼만_빠지고_품목은_다시_대기() {
            var o = orders.create(order("smartstore", clicker, 1, brown));
            long before = stock.filament(brown).totalG();
            var job = print.start("X2D", List.of(itemOf(o)), Map.of(brown, 100));
            assertThatThrownBy(() -> print.fail(job.id(), 50, "아무 이유")).hasMessageContaining("사유");
            print.fail(job.id(), 50, "베드 안착 불량");
            assertThat(stock.filament(brown).totalG()).isEqualTo(before - 50);
            assertThat(print.waiting()).extracting(PrintService.WaitingItem::itemId).contains(itemOf(o));
            assertThat(stock.part(sw).qty()).isEqualTo(30);   // 부자재는 안 빠짐
        }

        @Test
        void 출력_취소는_재료가_그대로() {
            var o = orders.create(order("smartstore", clicker, 1, brown));
            long before = stock.filament(brown).totalG();
            print.cancel(print.start("P1S", List.of(itemOf(o)), Map.of(brown, 100)).id());
            assertThat(stock.filament(brown).totalG()).isEqualTo(before);
            assertThat(orders.get(o.id()).stage()).isEqualTo(Stage.RECEIVED);
        }

        @Test
        void 입금_전_품목_바쁜_프린터_16색_초과는_시작할_수_없다() {
            var unpaid = orders.create(order("dm", clicker, 1, brown));
            assertThatThrownBy(() -> print.start("P1S", List.of(itemOf(unpaid)), Map.of())).hasMessageContaining("출력할 수 없는");

            var a = orders.create(order("smartstore", clicker, 1, brown));
            var b = orders.create(order("smartstore", clicker, 1, brown));
            print.start("P1S", List.of(itemOf(a)), Map.of(brown, 10));
            assertThatThrownBy(() -> print.start("P1S", List.of(itemOf(b)), Map.of(brown, 10))).hasMessageContaining("이미 출력 중");
            assertThatThrownBy(() -> print.start("A1", List.of(itemOf(b)), Map.of(white, 10))).hasMessageContaining("없는 색");

            List<Long> nine = LongStream.range(0, 9).mapToObj(i -> catalog.createFilament(new FilamentForm("PLA", "A" + i, null, 0, 0, 0))).toList();
            List<Long> nine2 = LongStream.range(0, 9).mapToObj(i -> catalog.createFilament(new FilamentForm("PLA", "B" + i, null, 0, 0, 0))).toList();
            var c = orders.create(new NewOrder("idus", "c", null, List.of(new NewItem(keyring, 1, nine, null))));
            var d = orders.create(new NewOrder("idus", "d", null, List.of(new NewItem(keyring, 1, nine2, null))));
            assertThatThrownBy(() -> print.start("X2D", List.of(itemOf(c), itemOf(d)), Map.of())).hasMessageContaining("최대 16");
        }

        @Test
        void 출력_예상치는_상품_예상g에_손실을_더해_색수로_나눈다() {
            var o = orders.create(order("smartstore", keyring, 2, white, black));   // 9g × 2 × 1.1 = 19.8 → 색당 9.9
            assertThat(print.estimate(List.of(itemOf(o)))).containsEntry(white, 10).containsEntry(black, 10);
        }
    }

    @Nested
    class 주문_취소 {
        @Test
        void 사유가_필요하고_출력_중이면_취소할_수_없다() {
            var o = orders.create(order("smartstore", clicker, 1, brown));
            assertThatThrownBy(() -> orders.cancel(o.id(), null)).hasMessageContaining("사유");
            var job = print.start("P1S", List.of(itemOf(o)), Map.of(brown, 10));
            assertThatThrownBy(() -> orders.cancel(o.id(), "고객 변심")).hasMessageContaining("출력 중");
            print.cancel(job.id());
            assertThat(orders.cancel(o.id(), "고객 변심").cancelReason()).isEqualTo("고객 변심");
        }

        @Test
        void 출력된_뒤_취소하면_부자재만_돌아오고_필라멘트는_안_돌아온다() {
            var o = orders.create(order("smartstore", clicker, 5, brown));
            long before = stock.filament(brown).totalG();
            print.complete(print.start("P1S", List.of(itemOf(o)), Map.of(brown, 100)).id());
            assertThat(stock.part(sw).qty()).isEqualTo(25);
            orders.cancel(o.id(), "고객 변심");
            assertThat(stock.part(sw).qty()).isEqualTo(30);
            assertThat(stock.filament(brown).totalG()).isEqualTo(before - 100);
        }
    }

    @Nested
    class 재고 {
        @Test
        void 빼기는_사유가_필요하고_있는_것보다_많이_뺄_수_없다() {
            assertThatThrownBy(() -> stock.stockOut(ItemType.PART, sw, "ea", 1, null)).hasMessageContaining("사유");
            assertThatThrownBy(() -> stock.stockOut(ItemType.PART, sw, "ea", 31, "파손·불량")).hasMessageContaining("30개뿐");
            stock.stockOut(ItemType.PART, sw, "ea", 5, "파손·불량");
            assertThat(stock.part(sw).qty()).isEqualTo(25);
            assertThatThrownBy(() -> stock.stockIn(ItemType.PART, sw, "g", 1)).hasMessageContaining("단위");
        }

        @Test
        void 직접_입력은_사유와_함께_되돌리고_기록은_남는다() {
            var m = stock.stockIn(ItemType.FILAMENT, white, "spool", 2);
            assertThat(stock.filament(white).spools()).isEqualTo(4);
            assertThatThrownBy(() -> stock.undo(m.id(), null)).hasMessageContaining("사유");
            var undone = stock.undo(m.id(), "수량 착오");
            assertThat(undone.undoReason()).isEqualTo("수량 착오");
            assertThat(stock.filament(white).spools()).isEqualTo(2);
            assertThat(stock.history(ItemType.FILAMENT, white)).anyMatch(h -> h.id() == m.id() && h.undoneAt() != null);
            assertThatThrownBy(() -> stock.undo(m.id(), "수량 착오")).hasMessageContaining("이미");
        }

        @Test
        void 출력으로_자동_차감된_기록은_되돌릴_수_없다() {
            var o = orders.create(order("smartstore", clicker, 1, brown));
            print.complete(print.start("P1S", List.of(itemOf(o)), Map.of(brown, 30)).id());
            var auto = stock.history(ItemType.FILAMENT, brown).get(0);
            assertThat(auto.auto()).isTrue();
            assertThatThrownBy(() -> stock.undo(auto.id(), "잘못 입력 (항목 착오)")).hasMessageContaining("되돌릴 수 없어요");
        }

        @Test
        void 이미_써버린_입고는_되돌릴_수_없다() {
            var in = stock.stockIn(ItemType.PART, ring, "ea", 10);   // 50 → 60
            stock.stockOut(ItemType.PART, ring, "ea", 55, "샘플·개인 사용");   // 5 남음
            assertThatThrownBy(() -> stock.undo(in.id(), "수량 착오")).hasMessageContaining("이미 사용해서");
        }

        @Test
        void 부족해지는_순간_한_번만_알리고_다시_채우면_초기화() {
            stock.stockOut(ItemType.PART, sw, "ea", 11, "파손·불량");   // 30 → 19 (기준 20)
            stock.stockOut(ItemType.PART, sw, "ea", 1, "파손·불량");    // 18, 이미 부족 → 다시 안 보냄
            verify(notifier, times(1)).send(contains("클리커 스위치"));
            stock.stockIn(ItemType.PART, sw, "ea", 10);                   // 28 → 기준 이상
            stock.stockOut(ItemType.PART, sw, "ea", 9, "파손·불량");    // 19 → 다시 부족
            verify(notifier, times(2)).send(contains("클리커 스위치"));
        }
    }

    @Nested
    class 홈 {
        @Test
        void 할_일은_급한_순으로_모이고_영역과_버튼이_붙는다() {
            orders.create(new NewOrder("smartstore", "오늘마감", LocalDate.now(), List.of(new NewItem(clicker, 1, List.of(brown), null))));
            orders.create(new NewOrder("dm", "입금대기", LocalDate.now().plusDays(5), List.of(new NewItem(clicker, 1, List.of(brown), null))));
            stock.stockOut(ItemType.FILAMENT, black, "spool", 1, "파손·불량");   // 검정 0스풀 → 부족

            // 다른 영역(인테리어 주 1회 팁 등)도 홈에 할 일을 내므로 3D 것만 본다
            List<Task> tasks = home.tasks().stream().filter(t -> t.area() == Area.THREE_D).toList();
            assertThat(tasks).isNotEmpty();
            assertThat(tasks.get(0).urgency()).isEqualTo(Task.Urgency.RED);
            assertThat(tasks).anyMatch(t -> t.title().contains("오늘마감") && t.urgency() == Task.Urgency.RED);
            assertThat(tasks).anyMatch(t -> t.title().contains("PETG 검정 부족") && t.actions().get(0).kind().equals("stock.in"));
            assertThat(tasks).anyMatch(t -> t.title().contains("입금 확인") && t.actions().get(0).kind().equals("order.pay"));
            assertThat(home.todaySchedule()).anyMatch(s -> s.title().contains("오늘마감 출고 마감") && s.time().equals("종일"));
        }

        @Test
        void 이번_달_매출은_입금된_주문만() {
            orders.create(order("dm", clicker, 2, brown));             // 입금 전 → 제외
            orders.create(order("smartstore", keyring, 3, white));     // 27,000
            var o = orders.create(order("dm", clicker, 1, brown));
            orders.confirmPayment(o.id());                              // 12,000
            var sales = orders.monthSales();
            assertThat(sales.orders()).isEqualTo(2);
            assertThat(sales.sales()).isEqualTo(39000);
        }
    }
}
