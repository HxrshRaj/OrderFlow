-- Search also matches a substring of the SKU; without this the whole OR falls back to a full scan.
CREATE INDEX idx_inventory_item_sku_trgm ON inventory_item USING GIN (lower(sku) gin_trgm_ops);
-- An empty search lists the first items by name.
CREATE INDEX idx_inventory_item_name ON inventory_item (name, id);
