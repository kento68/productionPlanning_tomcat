package util;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;
import javax.servlet.http.HttpServletResponse;

/**
 * CSVはｻｰﾊﾞｰの管理された置場に保存した同一ﾌｧｲﾙをﾌﾞﾗｳｻﾞへ返す。
 * 外部入力のﾊﾟｽやﾌｧｲﾙ名は受け取らない。保存失敗時に成功扱いしない。
 */
public final class CsvExportStore {
    private CsvExportStore() {}
    @FunctionalInterface public interface Content { void write(Writer writer) throws Exception; }
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.ROOT);

    public static Path directory() {
        String fallback = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")
                ? "."
                : "/var/samba/Data_Transfer/ProductionPlanning_tomcat/Download_Files";
        return Path.of(MasterConfig.value("PRODUCTION_CSV_EXPORT_DIR",fallback)).toAbsolutePath().normalize();
    }

    private static String safe(String text) {
        String result = (text == null ? "" : text).replaceAll("[^A-Za-z0-9_-]", "_");
        if (result.isBlank() || result.length() > 75)
            throw new IllegalArgumentException("CSVﾌｧｲﾙ名の指定が不正です。");
        return result;
    }

    public static Path save(String basename, Content contents) throws IOException {
        Path directory = directory();
        Files.createDirectories(directory);
        if (!Files.isDirectory(directory) || !Files.isWritable(directory))
            throw new IOException("CSV保存先に書き込めません。Tomcatの実行権限を確認してください。");
        String factory = safe(MasterConfig.value("PRODUCTION_FACTORY", "default"));
        String name = safe(basename) + "_" + factory + "_" + TIME.format(LocalDateTime.now()) + "_"
                + UUID.randomUUID().toString().substring(0,8) + ".csv";
        Path temp = Files.createTempFile(directory, ".export-", ".tmp");
        Path destination = directory.resolve(name);
        boolean moved = false;
        try {
            try (Writer writer = new BufferedWriter(new OutputStreamWriter(
                    Files.newOutputStream(temp, StandardOpenOption.TRUNCATE_EXISTING),StandardCharsets.UTF_8))) {
                writer.write('\uFEFF');
                try { contents.write(writer); }
                catch (Exception ex) {
                    if (ex instanceof IOException io) throw io;
                    throw new IOException("CSVﾃﾞｰﾀを生成できませんでした。",ex);
                }
            }
            try { Files.move(temp,destination,StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException ex) { Files.move(temp,destination); }
            moved = true;
            return destination;
        } finally { if (!moved) Files.deleteIfExists(temp); }
    }

    public static void deliver(HttpServletResponse response,String basename,Content contents) throws IOException {
        Path saved = save(basename, contents);
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=\"" + saved.getFileName() + "\"");
        response.setHeader("Cache-Control", "no-store");
        response.setContentLengthLong(Files.size(saved));
        try (InputStream input = Files.newInputStream(saved)) { input.transferTo(response.getOutputStream()); }
    }
}
