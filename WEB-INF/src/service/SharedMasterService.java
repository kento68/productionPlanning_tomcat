package service;

import java.util.*;
import com.google.gson.Gson;
import dao.*;
import model.*;
import util.*;

/** 既存品番から設備別条件を作成する業務処理。既存ﾏｽﾀへの更新SQLは発行しない。 */
public final class SharedMasterService {
    /** 既存品番を選んで設備条件を作る。再選択は同一ﾘﾝｸを返し、手動修正を上書きしない。 */
    public long link(String externalId, String machine, String cycle, User user) throws Exception {
        if (!user.admin())
            throw new IllegalArgumentException("品目条件の作成には管理者権限が必要です。");
        var shared = new SharedMasterDAO().find(externalId);
        String source = MasterConfig.partsTable() + ":" + externalId;
        var raw = new LinkedHashMap<String, String>();
        raw.put("machine_code", machine);
        raw.put("display_name",
                Objects.toString(shared.get("part_number"), "") + " " + Objects.toString(shared.get("part_name"), ""));
        raw.put("search_key", machine + "/" + raw.get("display_name"));
        raw.put("cycle_seconds", cycle);
        raw.put("cavities", shared.get("cavities"));
        // 既存の品番とAsplus品番は同一とは限らないので自動転記しない。
        var values = Inputs.validate(Entity.byRoute("Items"), raw);
        String key = "shared:" + java.util.UUID.nameUUIDFromBytes(
                (source + ":" + values.get("machine_code")).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return Database.transaction(c -> {
            var existing = new RecordDAO().findBySourceKey(c, Entity.byRoute("Items"), key);
            if (existing != null) {
                if (Inputs.truth(existing.get("deleted")))
                    throw new IllegalArgumentException("同じ連携品目が無効化されています。先に復元方針を確認してください。");
                return Long.parseLong(existing.get("id"));
            }
            Map<String, Object> provenance = new LinkedHashMap<>();
            provenance.put("shared_table", MasterConfig.partsTable());
            provenance.put("shared_id", externalId);
            provenance.put("snapshot", shared);
            return new RecordDAO().save(c, Entity.byRoute("Items"), values, null, 0, user, key,
                    new Gson().toJson(provenance));
        });
    }
}
