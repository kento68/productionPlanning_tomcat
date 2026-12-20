package service;

import java.nio.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import com.google.gson.*;
import com.google.gson.reflect.TypeToken;
import model.*;
import dao.RecordDAO;
import dao.ImportDAO;
import model.ImportPreviewRow;
import util.Database;
import util.Inputs;

/** 取込はﾌﾟﾚﾋﾞｭｰをDBへ永続化し、確定時に対象版を再照合する。ｻｰﾊﾞｰ再起動後も確認できる。 */
public final class ImportService {
    private final RecordDAO dao = new RecordDAO();
    private final Gson gson = new Gson();
    public record Draft(String route, String key, Map<String, String> data, String original, String message,
            boolean error) {
    }
    private static String val(Map<String, ExcelReader.Cell> r, String c) {
        return ExcelReader.value(r, c);
    }

    private static Map<String, String> map(String... v) {
        Map<String, String> r = new LinkedHashMap<>();
        for (int i = 0; i < v.length; i += 2)
            r.put(v[i], v[i + 1]);
        return r;
    }

    private String original(Object v) {
        return gson.toJson(v);
    }

    private Draft draft(String route, String key, Map<String, String> data, Object raw) {
        return new Draft(route, key, data, original(raw), "", false);
    }

    private String num(String s) {
        if (s == null || s.isBlank() || s.equals("-"))
            return null;
        return new java.math.BigDecimal(s).toPlainString();
    }

    private List<Draft> excel(Path file) throws Exception {
        List<Draft> out = new ArrayList<>();
        List<ExcelReader.Sheet> sheets = new ExcelReader().read(file);
        Map<String, ExcelReader.Sheet> byName = new HashMap<>();
        for (var sh : sheets)
            byName.put(sh.name(), sh);
        for (String required : List.of("Feuil1", "Feuil2", "holiday"))
            if (!byName.containsKey(required))
                throw new IllegalArgumentException(required + "ｼｰﾄがありません。");
        Set<String> machineCodes = new HashSet<>(), materialCodes = new HashSet<>();
        Map<String, String> itemKeys = new HashMap<>();
        Map<String, Draft> stockByMaterial = new LinkedHashMap<>();
        for (var entry : byName.get("Feuil2").rows().entrySet()) {
            int row = entry.getKey();
            var r = entry.getValue();
            if (row < 2 || val(r, "A") == null || val(r, "B") == null)
                continue;
            String key = "excel:Feuil2:" + row;
            try {
                String machine = val(r, "A"), search = val(r, "C");
                if (search == null)
                    search = machine + "/" + val(r, "B");
                if (machineCodes.add(machine))
                    out.add(draft("Machines", "machine:" + machine,
                            map("code", machine, "label", machine, "color", "#37A29B"), r));
                String cycle = null, cycleNote = null;
                try {
                    cycle = num(val(r, "D"));
                } catch (NumberFormatException ex) {
                    cycleNote = val(r, "D");
                }
                Map<String, String> data = map("machine_code", machine, "display_name", val(r, "B"), "search_key",
                        search, "cycle_seconds", cycle, "cycle_note", cycleNote, "cavities", num(val(r, "E")),
                        "takeout", val(r, "F"), "posting", val(r, "G"), "setup_hours", num(val(r, "H")), "asplus_code",
                        val(r, "I"), "order_no", val(r, "J"), "last_result_date", ExcelReader.date(val(r, "K")));
                out.add(new Draft("Items", key, data, original(r),
                        cycleNote == null ? "" : "ｻｲｸﾙ欄が文字列。原文補足を保持し、自動計算は未設定扱い。", false));
                itemKeys.put(search, key);
                String[] names = {"M", "P", "S", "V"}, weights = {"N", "Q", "T", "W"}, stocks = {"O", "R", "U", "X"};
                for (int i = 0; i < 4; i++)
                    if (val(r, names[i]) != null) {
                        String code = val(r, names[i]);
                        if (materialCodes.add(code))
                            out.add(draft("Materials", "material:" + code, map("code", code), r));
                        String weight = num(val(r, weights[i]));
                        out.add(new Draft("Components", key + ":material:" + (i + 1),
                                map("item_id", "@" + key, "slot", String.valueOf(i + 1), "material_code", code,
                                        "unit_grams", weight),
                                original(r), weight == null ? "単量未設定を保持。必要量計算は保留。" : "", false));
                        if (val(r, stocks[i]) != null)
                            stockByMaterial.put(code, draft("Stocks", "excel:stock:" + code,
                                    map("material_code", code, "quantity_kg", num(val(r, stocks[i])), "observed_at",
                                            LocalDateTime.now(ZoneId.of("Asia/Tokyo")).toString(), "origin",
                                            "Excel保存値（取得時点不明）"),
                                    r));
                    }
            } catch (Exception ex) {
                out.add(new Draft("Items", key, Map.of(), original(r), "列形式・数量・実績日を確認してください。", true));
            }
        }
        out.addAll(stockByMaterial.values());
        var settingRows = byName.get("Feuil2").rows();
        for (var setting : Map.of("long_gap_years", 7, "long_gap_months", 9).entrySet()) {
            var row = settingRows.get(setting.getValue());
            if (row != null)
                out.add(draft("Settings", "excel:setting:" + setting.getKey(),
                        map("setting_key", setting.getKey(), "setting_value", val(row, "L")), row));
        }
        for (var entry : byName.get("Feuil1").rows().entrySet()) {
            int row = entry.getKey();
            var r = entry.getValue();
            // Aの採番だけ・時間軸だけの行は予定に数えない。
            if (row < 5 || r.entrySet().stream().noneMatch(x -> x.getKey().length() == 1 && x.getKey().charAt(0) >= 'B'
                    && x.getKey().charAt(0) <= 'Q' && x.getValue().value() != null))
                continue;
            String key = "excel:Feuil1:" + row;
            try {
                String machine = val(r, "E"), name = val(r, "F");
                if (machine == null || name == null)
                    throw new IllegalArgumentException();
                if (machineCodes.add(machine))
                    out.add(draft("Machines", "machine:" + machine,
                            map("code", machine, "label", machine, "color", "#777777"), r));
                Map<String, String> data = map("display_order", String.valueOf(row - 4), "remarks", val(r, "B"),
                        "order_quantity", num(val(r, "C")), "due_date", ExcelReader.date(val(r, "D")), "machine_code",
                        machine, "display_name", name, "work_type", "生産", "cycle_seconds", num(val(r, "G")), "cavities", num(val(r, "H")),
                        "required_quantity", num(val(r, "I")), "status", val(r, "K"), "start_date",
                        ExcelReader.date(val(r, "L")), "calculated_end_date", ExcelReader.date(val(r, "M")),
                        "manual_end_date", ExcelReader.date(val(r, "N")), "start_time", ExcelReader.time(val(r, "O")),
                        "calculated_end_time", ExcelReader.time(val(r, "P")), "manual_end_time",
                        ExcelReader.time(val(r, "Q")));
                String hours = num(val(r, "J"));
                boolean manual = data.get("cycle_seconds") == null || data.get("cavities") == null
                        || "段取".equals(machine);
                data.put(manual ? "manual_hours" : "calculated_hours", hours);
                if (itemKeys.containsKey(name))
                    data.put("item_id", "@" + itemKeys.get(name));
                out.add(new Draft("Plans", key, data, original(r),
                        manual ? "自動計算条件不足。保存済み工数を手動値として保持。" : !itemKeys.containsKey(name) ? "ﾏｽﾀ未一致。原文と条件を保持。" : "",
                        false));
            } catch (Exception ex) {
                out.add(new Draft("Plans", key, Map.of(), original(r), "設備・品名・日付・数値の確認が必要です。", true));
            }
        }
        for (var entry : byName.get("holiday").rows().entrySet())
            if (entry.getKey() >= 3 && val(entry.getValue(), "A") != null) {
                try {
                    out.add(draft("Holidays", "excel:holiday:" + entry.getKey(),
                            map("holiday_date", ExcelReader.date(val(entry.getValue(), "A")), "label", "Excel移行"),
                            entry.getValue()));
                } catch (Exception ex) {
                    out.add(new Draft("Holidays", "excel:holiday:" + entry.getKey(), Map.of(),
                            original(entry.getValue()), "休日の日付を確認してください。", true));
                }
            }
        return out;
    }

    /** AsplusはD品番/B手配/C実績日。同品番は元VBAどおり最後の行を採用し、計画には触れない。 */
    private List<Draft> asplus(Path file, String charset) throws Exception {
        if (!Set.of("UTF-8", "MS932").contains(charset))
            throw new IllegalArgumentException("文字ｺｰﾄﾞが不正です。");
        String text = Charset.forName(charset).newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(Files.readAllBytes(file)))
                .toString();
        List<List<String>> csv = new CsvReader().read(text);
        Map<String, List<String>> latest = new LinkedHashMap<>();
        for (int i = 1; i < csv.size(); i++) {
            var row = csv.get(i);
            if (row.size() < 4)
                throw new IllegalArgumentException("CSV " + (i + 1) + "行の列数が不足しています。");
            latest.put(row.get(3), row);
        }
        List<Draft> out = new ArrayList<>();
        List<Map<String, String>> items = dao.list(Entity.byRoute("Items"), "", 0, 100000);
        for (var entry : latest.entrySet()) {
            boolean found = false;
            for (var item : items)
                if (entry.getKey().equals(item.get("asplus_code"))) {
                    found = true;
                    Map<String, String> data = new LinkedHashMap<>(item);
                    data.put("order_no", entry.getValue().get(1));
                    data.put("last_result_date", ExcelReader.date(entry.getValue().get(2)));
                    out.add(draft("Items", "id:" + item.get("id"), data, entry.getValue()));
                }
            if (!found)
                out.add(new Draft("Items", "unmatched:" + out.size(), Map.of(), original(entry.getValue()),
                        "Asplus品番がﾏｽﾀにありません。ﾏｽﾀを整備してから別ﾌｧｲﾙで再取込してください。", true));
        }
        return out;
    }

    private List<Draft> external(Path file, String kind) throws Exception {
        List<ExcelReader.Sheet> sheets = new ExcelReader().read(file);
        List<Draft> out = new ArrayList<>();
        if (kind.equals("inventory")) {
            var sheet = sheets.stream().filter(s -> s.name().equals("MaterialInventoryListLog")).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("MaterialInventoryListLogがありません。"));
            Map<String, Map<String, ExcelReader.Cell>> latest = new LinkedHashMap<>();
            for (var entry : sheet.rows().entrySet())
                if (entry.getKey() >= 2 && val(entry.getValue(), "A") != null)
                    latest.put(val(entry.getValue(), "A"), entry.getValue());
            for (var entry : latest.entrySet()) {
                out.add(draft("Materials", "material:" + entry.getKey(), map("code", entry.getKey()),
                        entry.getValue()));
                out.add(draft("Stocks", "inventory:" + entry.getKey(),
                        map("material_code", entry.getKey(), "quantity_kg", num(val(entry.getValue(), "F")),
                                "observed_at", LocalDateTime.now(ZoneId.of("Asia/Tokyo")).toString(), "origin",
                                "MaterialInventoryListData"),
                        entry.getValue()));
            }
        } else {
            List<Map<String, String>> items = dao.list(Entity.byRoute("Items"), "", 0, 100000);
            Set<String> materials = new HashSet<>();
            List<Map<String, String>> existingComponents = dao.list(Entity.byRoute("Components"), "", 0, 100000);
            for (var sheet : sheets) {
                // VBAは一致する各行を順に転記するため、同一設備・品番は最終行を採用する。
                // 同じ構成を複数回更新すると版競合になるので、ﾌﾟﾚﾋﾞｭｰ前に最終行を確定する。
                Map<String, Map.Entry<Integer, Map<String, ExcelReader.Cell>>> latest = new LinkedHashMap<>();
                for (var entry : sheet.rows().entrySet())
                    if (entry.getKey() >= 3 && val(entry.getValue(), "A") != null)
                        latest.put(val(entry.getValue(), "A"), entry);
                for (var entry : latest.values()) {
                    var row = entry.getValue();
                    boolean found = false;
                    for (var item : items)
                        if (sheet.name().equals(item.get("machine_code"))
                                && val(row, "A").equals(item.get("asplus_code"))) {
                            found = true;
                            String[] names = {"D", "G", "J", "M"}, weights = {"E", "H", "K", "N"};
                            for (int slot = 0; slot < 4; slot++) {
                                if (val(row, names[slot]) != null) {
                                    String material = val(row, names[slot]);
                                    if (materials.add(material))
                                        out.add(draft("Materials", "material:" + material, map("code", material), row));
                                    out.add(draft("Components", "component:" + item.get("id") + ":" + (slot + 1),
                                            map("item_id", item.get("id"), "slot", String.valueOf(slot + 1),
                                                    "material_code", material, "unit_grams",
                                                    num(val(row, weights[slot]))),
                                            row));
                                } else
                                    for (var component : existingComponents)
                                        if (item.get("id").equals(component.get("item_id"))
                                                && String.valueOf(slot + 1).equals(component.get("slot"))) {
                                            // 元VBAの空欄転記は材料構成の解除。ﾌﾟﾚﾋﾞｭｰで明示してから論理削除する。
                                            Map<String, String> data = new LinkedHashMap<>(component);
                                            data.put("_delete", "true");
                                            out.add(new Draft("Components",
                                                    "component:" + item.get("id") + ":" + (slot + 1), data,
                                                    original(row), "取込元が空欄のため、この材料構成を無効化します。", false));
                                        }
                            }
                        }
                    if (!found)
                        out.add(new Draft("Items", "unmatched:" + sheet.name() + ":" + entry.getKey(), Map.of(),
                                original(row), "設備・Asplus品番の一致する品目がありません。", true));
                }
            }
        }
        return out;
    }

    public long preview(Path file, String filename, String kind, String charset, User user) throws Exception {
        if (!Set.of("excel", "asplus", "material", "inventory").contains(kind))
            throw new IllegalArgumentException("取込種別が不正です。");
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        List<Draft> parsed;
        try {
            parsed = kind.equals("excel")
                    ? excel(file)
                    : kind.equals("asplus") ? asplus(file, charset) : external(file, kind);
            if (parsed.isEmpty())
                throw new IllegalArgumentException("取込対象がありません。");
        } catch (Exception ex) {
            // 構文・文字ｺｰﾄﾞｴﾗｰも履歴へ保存し、成功したように見せない。原ﾌｧｲﾙは改変しない。
            parsed = List.of(new Draft("Items", "parse-error", Map.of(), null,
                    "ﾌｧｲﾙ形式・文字ｺｰﾄﾞ・列・日付を確認してください。取込解析を完了できませんでした。", true));
        }
        final List<Draft> drafts = parsed;
        String jobKind = kind.equals("asplus") ? kind + "-" + charset : kind;
        return Database.transaction(c -> {
            ImportDAO imports = new ImportDAO();
            Long existing = imports.findJob(c, hash, jobKind);
            if (existing != null)
                return existing;
            long job = imports.insertJob(c, hash, jobKind, filename, user.id());
            int no = 0;
            for (Draft d : drafts) {
                Entity e = Entity.byRoute(d.route);
                Long target = null;
                Long version = null;
                String message = d.message;
                boolean error = d.error;
                String before = null;
                var snapshot = dao.importTarget(c, e, d.key, d.data);
                if (snapshot != null) {
                    target = Long.valueOf(snapshot.get("id"));
                    version = Long.valueOf(snapshot.get("version"));
                    before = gson.toJson(snapshot);
                    if (Inputs.truth(snapshot.get("deleted"))) {
                        if (d.route.equals("Components") && kind.equals("material"))
                            message = "無効化済みの材料構成を取込内容で再有効化します。";
                        else {
                            error = true;
                            message = "対象が無効化されています。復元方針の確認が必要です。";
                        }
                    }
                }
                // 外部取込で手動修正を無断上書きしない。Excel再移行の既存行は保留する。
                if (kind.equals("excel") && target != null
                        && !Set.of("Machines", "Materials", "Stocks").contains(d.route)) {
                    error = true;
                    message = "既存行があります。初回移行は空の新規ｽｷｰﾏへ実施してください。";
                }
                for (var f : e.fields()) {
                    String v = d.data.get(f.name());
                    if (!error && f.required() && (v == null || v.isBlank())) {
                        error = true;
                        message = f.label() + "がありません。";
                    }
                    if (v != null && v.length() > 255) {
                        error = true;
                        message = "255文字を超える値があります。";
                    }
                }
                imports.insertRow(c, new ImportPreviewRow(job, ++no, d.route, d.key, target, version,
                        gson.toJson(d.data), d.original, message, error, before));
            }
            RecordDAO.audit(c, user, "import_jobs", job, "PREVIEW",
                    gson.toJson(Map.of("rows", drafts.size(), "hash", hash)));
            return job;
        });
    }

    public void commit(long job, User user) throws Exception {
        if (!user.admin())
            throw new IllegalArgumentException("管理者権限が必要です。");
        Database.transaction(c -> {
            ImportDAO imports = new ImportDAO();
            String kind = imports.lockPreviewKind(c, job);
            List<Map<String, String>> rows = rows(c, job);
            if (rows.stream()
                    .anyMatch(r -> "1".equals(r.get("has_error")) || "TRUE".equalsIgnoreCase(r.get("has_error"))))
                throw new IllegalArgumentException("保留・ｴﾗｰ行があります。元ﾃﾞｰﾀを確認してください。");
            Map<String, Long> refs = new HashMap<>();
            for (var row : rows) {
                Entity e = Entity.byRoute(row.get("entity_name"));
                Map<String, String> data = gson.fromJson(row.get("data_json"),
                        new TypeToken<LinkedHashMap<String, String>>() {
                        }.getType());
                for (var entry : data.entrySet())
                    if (entry.getValue() != null && entry.getValue().startsWith("@excel:")) {
                        Long id = refs.get(entry.getValue().substring(1));
                        if (id == null)
                            throw new IllegalArgumentException("品目参照を解決できません。");
                        entry.setValue(id.toString());
                    }
                Long id = row.get("target_id") == null ? null : Long.valueOf(row.get("target_id"));
                long version = row.get("target_version") == null ? 0 : Long.parseLong(row.get("target_version"));
                if ("true".equals(data.get("_delete"))) {
                    dao.delete(c, e, Objects.requireNonNull(id), version, user);
                    continue;
                }
                if (id != null && e.route().equals("Components") && kind.equals("material")) {
                    dao.restore(c, e, id, version);
                }
                if (id != null && (e.route().equals("Machines") || e.route().equals("Materials"))) {
                    var current = dao.find(c, e, id);
                    if (Long.parseLong(current.get("version")) != version)
                        throw new IllegalArgumentException("ﾌﾟﾚﾋﾞｭｰ後にﾏｽﾀが変更されました。");
                    refs.put(row.get("source_key"), id);
                    continue;
                }
                // 在庫は履歴追加。取得値で過去ｽﾅｯﾌﾟｼｮｯﾄを上書きしない。
                if (e.route().equals("Stocks")) {
                    id = null;
                    version = 0;
                }
                String source = e.route().equals("Stocks")
                        ? row.get("source_key") + ":job:" + job
                        : row.get("source_key");
                long saved = dao.save(c, e, data, id, version, user, source, row.get("original_json"));
                refs.put(row.get("source_key"), saved);
            }
            imports.markCommitted(c, job);
            RecordDAO.audit(c, user, "import_jobs", job, "COMMIT",
                    gson.toJson(Map.of("rows", rows.size(), "kind", kind)));
            return null;
        });
    }

    public List<Map<String, String>> rows(Connection c, long job) throws SQLException {
        return new ImportDAO().rows(c, job);
    }
}
