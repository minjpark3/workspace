package com.mjos.printing;

import com.mjos.core.BusinessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 필라멘트·부자재·상품 등록, 수정, 숨기기.
 * 삭제 대신 숨긴다: 예전 주문과 재고 기록이 깨지지 않게. 숨긴 항목은 목록·주문 입력에 나오지 않는다.
 */
@Service
public class CatalogService {

    public static final Set<String> MATERIALS = Set.of("PLA", "PETG", "TPU", "ABS", "기타");

    public record FilamentForm(String material, String colorName, String hex, Integer minSpools, Integer initialSpools, Integer initialOpenG) {}

    public record PartForm(String name, Integer minQty, Integer initialQty) {}

    public record ProductForm(String name, Integer price, Integer gramsEst, Map<Long, Integer> parts) {}

    public record Product(long id, String name, int price, int gramsEst, List<ProductPart> parts) {}

    public record ProductPart(long partId, String partName, int qty) {}

    private final JdbcClient jdbc;
    private final StockService stock;

    public CatalogService(JdbcClient jdbc, StockService stock) {
        this.jdbc = jdbc;
        this.stock = stock;
    }

    // ------------------------------------------------------------ 필라멘트
    @Transactional
    public long createFilament(FilamentForm f) {
        validate(f);
        long id = unique(() -> jdbc.sql("insert into filaments(material, color_name, hex, min_spools) values (?,?,?,?) returning id")
                .params(f.material(), f.colorName().trim(), hex(f.hex()), nz(f.minSpools(), 1)).query(Long.class).single());
        stock.initial(StockService.ItemType.FILAMENT, id, "spool", nz(f.initialSpools(), 0));
        int open = nz(f.initialOpenG(), 0);
        if (open > 1000) throw new BusinessException("쓰는 중인 스풀은 1000g 이하로 적어주세요");
        stock.initial(StockService.ItemType.FILAMENT, id, "g", open);
        return id;
    }

    public void updateFilament(long id, FilamentForm f) {
        validate(f);
        int n = unique(() -> jdbc.sql("update filaments set material=?, color_name=?, hex=?, min_spools=? where id=? and not hidden")
                .params(f.material(), f.colorName().trim(), hex(f.hex()), nz(f.minSpools(), 1), id).update());
        if (n == 0) throw new BusinessException("필라멘트가 없어요");
    }

    private static void validate(FilamentForm f) {
        if (f.material() == null || !MATERIALS.contains(f.material())) throw new BusinessException("소재를 골라주세요");
        if (f.colorName() == null || f.colorName().isBlank()) throw new BusinessException("색 이름을 적어주세요");
    }

    // ------------------------------------------------------------ 부자재
    @Transactional
    public long createPart(PartForm f) {
        if (f.name() == null || f.name().isBlank()) throw new BusinessException("이름을 적어주세요");
        long id = unique(() -> jdbc.sql("insert into parts(name, min_qty) values (?,?) returning id")
                .params(f.name().trim(), nz(f.minQty(), 0)).query(Long.class).single());
        stock.initial(StockService.ItemType.PART, id, "ea", nz(f.initialQty(), 0));
        return id;
    }

    public void updatePart(long id, PartForm f) {
        if (f.name() == null || f.name().isBlank()) throw new BusinessException("이름을 적어주세요");
        int n = unique(() -> jdbc.sql("update parts set name=?, min_qty=? where id=? and not hidden")
                .params(f.name().trim(), nz(f.minQty(), 0), id).update());
        if (n == 0) throw new BusinessException("부자재가 없어요");
    }

    // ------------------------------------------------------------ 상품
    @Transactional
    public long createProduct(ProductForm f) {
        validate(f);
        long id = unique(() -> jdbc.sql("insert into products(name, price, grams_est) values (?,?,?) returning id")
                .params(f.name().trim(), f.price(), nz(f.gramsEst(), 0)).query(Long.class).single());
        saveParts(id, f.parts());
        return id;
    }

    @Transactional
    public void updateProduct(long id, ProductForm f) {
        validate(f);
        int n = unique(() -> jdbc.sql("update products set name=?, price=?, grams_est=? where id=? and not hidden")
                .params(f.name().trim(), f.price(), nz(f.gramsEst(), 0), id).update());
        if (n == 0) throw new BusinessException("상품이 없어요");
        jdbc.sql("delete from product_parts where product_id = ?").param(id).update();
        saveParts(id, f.parts());
    }

    private static void validate(ProductForm f) {
        if (f.name() == null || f.name().isBlank()) throw new BusinessException("상품 이름을 적어주세요");
        if (f.price() == null || f.price() <= 0) throw new BusinessException("판매가를 적어주세요");
    }

    private void saveParts(long productId, Map<Long, Integer> parts) {
        if (parts == null) return;
        parts.forEach((partId, qty) -> {
            if (qty == null || qty <= 0) return;
            stock.part(partId);   // 없는 부자재면 예외
            jdbc.sql("insert into product_parts(product_id, part_id, qty) values (?,?,?)").params(productId, partId, qty).update();
        });
    }

    public List<Product> products() {
        return jdbc.sql("select id, name, price, grams_est from products where not hidden order by id")
                .query((rs, i) -> new Product(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getInt(4), productParts(rs.getLong(1))))
                .list();
    }

    public Product product(long id) {
        return jdbc.sql("select id, name, price, grams_est from products where id = ?").param(id)
                .query((rs, i) -> new Product(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getInt(4), productParts(rs.getLong(1))))
                .optional().orElseThrow(() -> new BusinessException("상품이 없어요"));
    }

    /** 숨긴 것까지 포함한 모든 색: 예전 주문의 색 견본을 그리기 위해 */
    public record ColorRef(long id, String name, String hex, boolean hidden) {}

    public List<ColorRef> allColors() {
        return jdbc.sql("select id, material || ' ' || color_name as name, hex, hidden from filaments order by id").query(ColorRef.class).list();
    }

    List<ProductPart> productParts(long productId) {
        return jdbc.sql("select pp.part_id, p.name as part_name, pp.qty from product_parts pp join parts p on p.id = pp.part_id where pp.product_id = ? order by p.id")
                .param(productId).query(ProductPart.class).list();
    }

    // ------------------------------------------------------------ 숨기기
    public void hide(String kind, long id) {
        String table = switch (kind) {
            case "filament" -> "filaments";
            case "part" -> "parts";
            case "product" -> "products";
            default -> throw new BusinessException("알 수 없는 종류");
        };
        if (jdbc.sql("update " + table + " set hidden = true where id = ? and not hidden").param(id).update() == 0) {
            throw new BusinessException("이미 숨겼거나 없는 항목이에요");
        }
    }

    // ------------------------------------------------------------ 도우미
    private static int nz(Integer v, int dflt) {
        if (v == null) return dflt;
        if (v < 0) throw new BusinessException("0 이상으로 적어주세요");
        return v;
    }

    private static String hex(String h) {
        return h != null && h.matches("#[0-9a-fA-F]{6}") ? h.toLowerCase() : "#cccccc";
    }

    private interface Sql<T> { T run(); }

    private static <T> T unique(Sql<T> s) {
        try {
            return s.run();
        } catch (DuplicateKeyException e) {
            throw new BusinessException("같은 이름이 이미 있어요");
        }
    }
}
