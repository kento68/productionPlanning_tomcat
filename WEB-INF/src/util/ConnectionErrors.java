package util;

import java.sql.SQLException;
import javax.naming.NamingException;

/** 接続障害を安全な案内へ変換する。URL・ﾕｰｻﾞｰ名・ﾊﾟｽﾜｰﾄﾞは画面へ返さない。 */
public final class ConnectionErrors {
    private ConnectionErrors() { }

    public static String message(Exception error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof NamingException)
                return "DB接続設定が見つかりません。管理者にTomcatのJNDI設定の確認を依頼してください。";
            if (cause instanceof SQLException sql) {
                String state = sql.getSQLState();
                if (sql.getErrorCode() == 1049)
                    return "接続先DBがまだ作成されていません。管理者に工場別DBの準備を依頼してください。";
                if (state != null && state.startsWith("08"))
                    return "DBｻｰﾊﾞｰへ接続できません。管理者にMySQLの起動状態・接続先・ﾈｯﾄﾜｰｸの確認を依頼してください。";
                if (state != null && state.startsWith("28"))
                    return "DB接続の認証に失敗しました。管理者に接続ﾕｰｻﾞｰと権限の確認を依頼してください。";
                if (state != null && state.startsWith("42"))
                    return "ﾕｰｻﾞｰﾏｽﾀを参照できません。管理者にﾃｰﾌﾞﾙ設定・参照権限の確認を依頼してください。";
            }
        }
        return "ﾕｰｻﾞｰ情報を取得できません。管理者にDB接続設定の確認を依頼してください。";
    }
}
