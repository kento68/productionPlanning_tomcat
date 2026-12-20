package model;

import java.io.Serializable;
import java.util.Set;

/** 認証後のloginUser。PINは保存せず、個人認証の結果と権限だけを保持する。 */
public record User(String id, String name, String authority, boolean individual) implements Serializable {
    public boolean admin() {
        return individual && "管理者".equals(authority);
    }

    public boolean edit() {
        return individual && authority != null && Set.of("管理者", "承認者", "作業者").contains(authority);
    }

    public boolean delete() {
        return individual && authority != null && Set.of("管理者", "承認者").contains(authority);
    }
}
