package service;

import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.zip.*;
import javax.xml.stream.*;

/** OOXML保存値を読み取る。日付書式に引きずられた識別子変換とﾏｸﾛ実行を避ける。 */
public final class ExcelReader {
    public record Cell(String value, String formula, String type, String style) {
    }
    public record Sheet(String name, Map<Integer, Map<String, Cell>> rows) {
    }
    private static XMLInputFactory factory() {
        XMLInputFactory f = XMLInputFactory.newFactory();
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        f.setProperty("javax.xml.stream.isSupportingExternalEntities", false);
        return f;
    }

    /** ﾌｧｲﾙの内部ﾊﾟｽを展開せず、ZIP内ｽﾄﾘｰﾑで読む。ｻｲｽﾞ上限で過大展開を防ぐ。 */
    private static byte[] bytes(ZipFile z, String name) throws IOException {
        ZipEntry e = z.getEntry(name);
        if (e == null)
            throw new IOException("Excelの構成が不足しています: " + name);
        if (e.getSize() > 180_000_000)
            throw new IOException("Excel内部ﾃﾞｰﾀが上限を超えています。");
        try (InputStream in = z.getInputStream(e)) {
            byte[] b = in.readNBytes(180_000_001);
            if (b.length > 180_000_000)
                throw new IOException("Excel内部ﾃﾞｰﾀが上限を超えています。");
            return b;
        }
    }

    private static XMLStreamReader xml(ZipFile z, String name) throws Exception {
        return factory().createXMLStreamReader(new ByteArrayInputStream(bytes(z, name)));
    }

    private static String attr(XMLStreamReader r, String n) {
        for (int i = 0; i < r.getAttributeCount(); i++)
            if (r.getAttributeLocalName(i).equals(n))
                return r.getAttributeValue(i);
        return null;
    }

    public List<Sheet> read(Path path) throws Exception {
        try (ZipFile z = new ZipFile(path.toFile())) {
            List<String> strings = new ArrayList<>();
            if (z.getEntry("xl/sharedStrings.xml") != null) {
                XMLStreamReader r = xml(z, "xl/sharedStrings.xml");
                StringBuilder s = null;
                while (r.hasNext()) {
                    int ev = r.next();
                    if (ev == 1 && r.getLocalName().equals("si"))
                        s = new StringBuilder();
                    else if (ev == 1 && r.getLocalName().equals("t") && s != null)
                        s.append(r.getElementText());
                    else if (ev == 2 && r.getLocalName().equals("si")) {
                        strings.add(s.toString());
                        s = null;
                    }
                }
                r.close();
            }
            Map<String, String> rel = new HashMap<>();
            XMLStreamReader r = xml(z, "xl/_rels/workbook.xml.rels");
            while (r.hasNext()) {
                if (r.next() == 1 && r.getLocalName().equals("Relationship")) {
                    String target = attr(r, "Target");
                    if (!"External".equals(attr(r, "TargetMode")))
                        rel.put(attr(r, "Id"), target.startsWith("/") ? target.substring(1) : "xl/" + target);
                }
            }
            r.close();
            Map<String, String> sheets = new LinkedHashMap<>();
            r = xml(z, "xl/workbook.xml");
            while (r.hasNext())
                if (r.next() == 1) {
                    if (r.getLocalName().equals("workbookPr")
                            && Set.of("1", "true").contains(Objects.toString(attr(r, "date1904"), "")))
                        throw new IllegalArgumentException("1904日付方式は確認が必要です。");
                    if (r.getLocalName().equals("sheet"))
                        sheets.put(attr(r, "name"), rel.get(attr(r, "id")));
                }
            r.close();
            List<Sheet> out = new ArrayList<>();
            for (var entry : sheets.entrySet()) {
                if (Set.of("Sheet1", "Sheet1 (2)", "ｼｽﾃﾑ構成（ﾌﾟﾛｸﾞﾗﾑ）").contains(entry.getKey()))
                    continue;
                Map<Integer, Map<String, Cell>> rows = new LinkedHashMap<>();
                r = xml(z, entry.getValue());
                String address = null, type = null, style = null, value = null, formula = null;
                boolean keep = false;
                while (r.hasNext()) {
                    int ev = r.next();
                    if (ev == 1 && r.getLocalName().equals("c")) {
                        address = attr(r, "r");
                        type = attr(r, "t");
                        style = attr(r, "s");
                        value = null;
                        formula = null;
                        String col = address.replaceAll("[0-9]", "");
                        keep = column(col) <= 56;
                    } else if (ev == 1 && address != null
                            && (r.getLocalName().equals("v") || r.getLocalName().equals("t"))) {
                        String text = r.getElementText();
                        if (keep)
                            value = value == null ? text : value + text;
                    } else if (ev == 1 && address != null && r.getLocalName().equals("f"))
                        formula = r.getElementText();
                    else if (ev == 2 && r.getLocalName().equals("c")) {
                        if (keep && (value != null || formula != null)) {
                            if ("s".equals(type) && value != null)
                                value = strings.get(Integer.parseInt(value));
                            int row = Integer.parseInt(address.replaceAll("[A-Z]", ""));
                            rows.computeIfAbsent(row, k -> new LinkedHashMap<>()).put(address.replaceAll("[0-9]", ""),
                                    new Cell(value, formula, type, style));
                        }
                        address = null;
                    }
                }
                r.close();
                out.add(new Sheet(entry.getKey(), rows));
            }
            return out;
        }
    }

    private static int column(String s) {
        int n = 0;
        for (char c : s.toCharArray())
            n = n * 26 + c - 'A' + 1;
        return n;
    }

    public static String value(Map<String, Cell> row, String c) {
        Cell cell = row.get(c);
        return cell == null ? null : cell.value;
    }

    /** Excel1900日付方式。1900/2/29の架空日付は保留。通常の日付範囲を限定する。 */
    public static String date(String s) {
        if (s == null || s.isBlank())
            return null;
        try {
            double v = Double.parseDouble(s);
            if (!Double.isFinite(v) || v < 61 || v > 2958465)
                throw new IllegalArgumentException();
            return LocalDate.of(1899, 12, 30).plusDays((long) v).toString();
        } catch (NumberFormatException ex) {
            return LocalDate.parse(s.replace('/', '-').split("[ T]")[0], java.time.format.DateTimeFormatter
                    .ofPattern("uuuu-M-d").withResolverStyle(java.time.format.ResolverStyle.STRICT)).toString();
        }
    }

    public static String time(String s) {
        if (s == null || s.isBlank())
            return null;
        try {
            double v = Double.parseDouble(s);
            if (!Double.isFinite(v) || v < 0 || v >= 1)
                throw new IllegalArgumentException("時刻は0時以上24時未満で指定してください。");
            long seconds = Math.round(v * 86400);
            return LocalTime.ofSecondOfDay(seconds % 86400).toString();
        } catch (NumberFormatException ex) {
            return LocalTime.parse(s.length() == 7 ? "0" + s : s).toString();
        }
    }
}
