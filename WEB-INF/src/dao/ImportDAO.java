package dao;

import java.sql.*;
import java.util.*;
import model.ImportPreviewRow;

/** 取込履歴・ﾌﾟﾚﾋﾞｭｰ行のSQLを集約する。ﾌｧｲﾙ解析や業務判定はServiceで行う。 */
public final class ImportDAO {
    /** ﾌｧｲﾙSHA-256と取込種別の完全一致。同一内容の二重登録を防止する。 */
    public Long findJob(Connection c, String hash, String kind) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("SELECT id FROM import_jobs WHERE file_hash=? AND kind=?")) {
            p.setString(1, hash);
            p.setString(2, kind);
            try (ResultSet rs = p.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /** PREVIEWを既定状態として親履歴を作り、採番IDを返す。 */
    public long insertJob(Connection c, String hash, String kind, String filename, String actor) throws SQLException {
        try (PreparedStatement p = c.prepareStatement(
                "INSERT INTO import_jobs(file_hash,kind,file_name,actor) VALUES(?,?,?,?)",
                Statement.RETURN_GENERATED_KEYS)) {
            p.setString(1, hash);
            p.setString(2, kind);
            p.setString(3, filename);
            p.setString(4, actor);
            p.executeUpdate();
            try (ResultSet rs = p.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** 元行・更新前の版・候補値を同一行へ保存し、確認画面と確定処理で共用する。 */
    public void insertRow(Connection c, ImportPreviewRow row) throws SQLException {
        try (PreparedStatement p = c.prepareStatement(
                "INSERT INTO import_job_rows(job_id,row_no,entity_name,source_key,target_id,target_version,data_json,original_json,message,has_error,before_json) VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
            p.setLong(1, row.jobId());
            p.setInt(2, row.rowNo());
            p.setString(3, row.entityName());
            p.setString(4, row.sourceKey());
            p.setObject(5, row.targetId());
            p.setObject(6, row.targetVersion());
            p.setString(7, row.dataJson());
            p.setString(8, row.originalJson());
            p.setString(9, row.message());
            p.setBoolean(10, row.hasError());
            p.setString(11, row.beforeJson());
            p.executeUpdate();
        }
    }

    /** 確定直前に親行をﾛｯｸし、二重確定を防ぐ。ﾛｯｸは呼出側のcommitまで保持する。 */
    public String lockPreviewKind(Connection c, long job) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("SELECT state,kind FROM import_jobs WHERE id=? FOR UPDATE")) {
            p.setLong(1, job);
            try (ResultSet rs = p.executeQuery()) {
                if (!rs.next() || !"PREVIEW".equals(rs.getString(1)))
                    throw new IllegalArgumentException("この取込は確定済みです。");
                return rs.getString(2);
            }
        }
    }

    /** 定期取込が、既に確定済みの同じﾌｧｲﾙを再確定しないための読取確認。 */
    public boolean isPreview(Connection c, long job) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("SELECT state FROM import_jobs WHERE id=?")) {
            p.setLong(1, job);
            try (ResultSet rs = p.executeQuery()) {
                return rs.next() && "PREVIEW".equals(rs.getString(1));
            }
        }
    }

    /** 業務ﾃﾞｰﾀと監査を保存した同じﾄﾗﾝｻﾞｸｼｮﾝで確定状態へ移す。 */
    public void markCommitted(Connection c, long job) throws SQLException {
        try (PreparedStatement p = c.prepareStatement(
                "UPDATE import_jobs SET state='COMMITTED',committed_at=CURRENT_TIMESTAMP WHERE id=?")) {
            p.setLong(1, job);
            p.executeUpdate();
        }
    }

    /** 1取込分のﾌﾟﾚﾋﾞｭｰを元行順で返す。 */
    public List<Map<String, String>> rows(Connection c, long job) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("SELECT * FROM import_job_rows WHERE job_id=? ORDER BY row_no")) {
            p.setLong(1, job);
            return read(p);
        }
    }

    /** 履歴画面は最新100件に制限し、過去の大量ﾌﾟﾚﾋﾞｭｰ本文は取得しない。 */
    public List<Map<String, String>> recent(Connection c) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("SELECT * FROM import_jobs ORDER BY id DESC LIMIT 100")) {
            return read(p);
        }
    }

    private List<Map<String, String>> read(PreparedStatement p) throws SQLException {
        List<Map<String, String>> rows = new ArrayList<>();
        try (ResultSet rs = p.executeQuery()) {
            while (rs.next())
                rows.add(RecordDAO.row(rs));
        }
        return rows;
    }
}
