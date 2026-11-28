-- U104: Rollback of V104__accounting_exports.sql (drops the whole export history, stored files included).
DROP TABLE IF EXISTS accounting_export_items;
DROP TABLE IF EXISTS accounting_exports;
