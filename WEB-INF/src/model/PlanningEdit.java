package model;

import java.io.Serializable;
import java.util.*;

/** 計画変更の受け渡し専用Model。JSONとｾｯｼｮﾝに保存するためSQLや計算処理を持たない。 */
public final class PlanningEdit {
    private PlanningEdit() {
    }

    /** before=nullは新規作成、delete=trueは無効化。afterは確定候補のｶﾗﾑ値。 */
    public record Change(Map<String, String> before, Map<String, String> after,
            boolean delete) implements Serializable {
    }

    /** tokenは二重確定を防ぐ識別子、expiresは有効期限のﾐﾘ秒、changesは全件一括確定対象。 */
    public record Proposal(String token, long expires, List<Change> changes) implements Serializable {
    }

    /** 直前の確定を取り消す逆操作。更新後versionも保持して他担当者の変更を保護する。 */
    public record Undo(List<Change> changes) implements Serializable {
    }

    /** rowsは確定した最新行、undoは同じｾｯｼｮﾝに保持する取消内容。 */
    public record Saved(List<Map<String, String>> rows, Undo undo) {
    }
}
