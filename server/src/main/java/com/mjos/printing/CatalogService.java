package com.mjos.printing;

import com.mjos.core.BusinessException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/** 상품·자재·BOM 등록. */
@Service
public class CatalogService {

    public record MaterialReq(@NotBlank String code, @NotBlank String kind, @NotBlank String name,
                              String material, String color, @NotBlank String unit,
                              BigDecimal unitCost, BigDecimal safetyStock) {}

    public record BomReq(@NotBlank String materialCode, @NotNull @Positive BigDecimal qtyPerUnit) {}

    public record ProductReq(@NotBlank String sku, @NotBlank String name, @NotNull BigDecimal price,
                             @Positive int printMinutes, BigDecimal packagingCost, BigDecimal lossFactor,
                             @Valid List<BomReq> bom) {}

    public record Product(long id, String sku, String name, BigDecimal price, int printMinutes,
                          BigDecimal packagingCost, BigDecimal lossFactor) {}

    public record BomRow(long materialId, String materialCode, String kind, BigDecimal qtyPerUnit, boolean isFilament,
                         BigDecimal unitCost) {}

    private final JdbcClient jdbc;

    public CatalogService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long upsertMaterial(MaterialReq r) {
        return jdbc.sql("""
                insert into materials(code, kind, name, material, color, unit, unit_cost, safety_stock)
                values (?,?,?,?,?,?,?,?)
                on conflict (code) do update set kind=excluded.kind, name=excluded.name, material=excluded.material,
                  color=excluded.color, unit=excluded.unit, unit_cost=excluded.unit_cost, safety_stock=excluded.safety_stock
                returning id""")
                .params(r.code().toUpperCase(), r.kind().toUpperCase(), r.name(), r.material(), r.color(), r.unit(),
                        r.unitCost() == null ? BigDecimal.ZERO : r.unitCost(),
                        r.safetyStock() == null ? BigDecimal.ZERO : r.safetyStock())
                .query(Long.class).single();
    }

    @Transactional
    public long upsertProduct(ProductReq r) {
        long id = jdbc.sql("""
                insert into products(sku, name, price, print_minutes, packaging_cost, loss_factor)
                values (?,?,?,?,?,?)
                on conflict (sku) do update set name=excluded.name, price=excluded.price, print_minutes=excluded.print_minutes,
                  packaging_cost=excluded.packaging_cost, loss_factor=excluded.loss_factor
                returning id""")
                .params(r.sku().toUpperCase(), r.name(), r.price(), r.printMinutes(),
                        r.packagingCost() == null ? BigDecimal.ZERO : r.packagingCost(),
                        r.lossFactor() == null ? new BigDecimal("1.10") : r.lossFactor())
                .query(Long.class).single();
        jdbc.sql("delete from product_bom where product_id = ?").param(id).update();
        if (r.bom() != null) {
            for (BomReq b : r.bom()) {
                var m = jdbc.sql("select id, kind from materials where code = ?").param(b.materialCode().toUpperCase())
                        .query((rs, i) -> new Object[]{rs.getLong(1), rs.getString(2)}).optional()
                        .orElseThrow(() -> new BusinessException("자재 코드 없음: " + b.materialCode()));
                jdbc.sql("insert into product_bom(product_id, material_id, qty_per_unit, is_filament) values (?,?,?,?)")
                        .params(id, m[0], b.qtyPerUnit(), "FILAMENT".equals(m[1])).update();
            }
        }
        return id;
    }

    public List<Product> products() {
        return jdbc.sql("select id, sku, name, price, print_minutes, packaging_cost, loss_factor from products where active order by sku")
                .query(Product.class).list();
    }

    public record ProductOption(long id, String sku, String name, BigDecimal price, int printMinutes, boolean hasFilament) {}

    public List<ProductOption> productOptions() {
        return jdbc.sql("""
                select p.id, p.sku, p.name, p.price, p.print_minutes,
                       exists(select 1 from product_bom b where b.product_id = p.id and b.is_filament) as has_filament
                from products p where p.active order by p.name""").query(ProductOption.class).list();
    }

    public Product productById(long id) {
        return jdbc.sql("select id, sku, name, price, print_minutes, packaging_cost, loss_factor from products where id = ?")
                .param(id).query(Product.class).optional().orElseThrow(() -> new BusinessException("상품 없음"));
    }

    public Product productBySku(String sku) {
        return jdbc.sql("select id, sku, name, price, print_minutes, packaging_cost, loss_factor from products where sku = ? and active")
                .param(sku.toUpperCase()).query(Product.class).optional()
                .orElseThrow(() -> new BusinessException("상품 SKU 없음: " + sku + " (/products 로 목록 확인)"));
    }

    public List<BomRow> bom(long productId) {
        return jdbc.sql("""
                select b.material_id, m.code as material_code, m.kind, b.qty_per_unit, b.is_filament, m.unit_cost
                from product_bom b join materials m on m.id = b.material_id where b.product_id = ?""")
                .param(productId).query(BomRow.class).list();
    }

    public record MaterialRef(long id, String code, BigDecimal unitCost) {}

    public String materialCode(long id) {
        return jdbc.sql("select code from materials where id = ?").param(id).query(String.class).optional()
                .orElseThrow(() -> new BusinessException("자재 없음"));
    }

    public MaterialRef material(String code) {
        return jdbc.sql("select id, code, unit_cost from materials where code = ?").param(code.toUpperCase())
                .query(MaterialRef.class).optional()
                .orElseThrow(() -> new BusinessException("자재 코드 없음: " + code));
    }
}
