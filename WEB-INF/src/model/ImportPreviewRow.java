package model;

/** import_job_rowsの保存内容。取込前の版と原文を保ち、確定時の競合検出に用いる。 */
public record ImportPreviewRow(long jobId, // import_jobs.id：親の取込履歴
        int rowNo, // ﾌﾟﾚﾋﾞｭｰ内の表示順
        String entityName, // Entity.routeに対応する保存対象
        String sourceKey, // 元ﾃﾞｰﾀの識別ｷｰ
        Long targetId, // nullは新規追加、値ありは既存行更新
        Long targetVersion, // ﾌﾟﾚﾋﾞｭｰ取得時のversion
        String dataJson, // 確定する候補値
        String originalJson, // 変換前の原文・数式ｷｬｯｼｭ
        String message, // 警告・保留理由
        boolean hasError, // trueの場合は取込全体の確定を禁止
        String beforeJson // 変更前の保存値
) {
}
