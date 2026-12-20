package service;

import java.util.*;

/** 引用符・ｶﾝﾏ・ｾﾙ内改行を含むCSVを読み、引用符の閉じ忘れを検出する。 */
public final class CsvReader {
    public List<List<String>> read(String text) {
        if (text.startsWith("\uFEFF"))
            text = text.substring(1);
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false, closed = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                        closed = true;
                    }
                } else
                    field.append(ch);
            } else if (ch == '"' && field.length() == 0 && !closed)
                quoted = true;
            else if (ch == ',' || ch == '\r' || ch == '\n') {
                row.add(field.toString());
                field.setLength(0);
                closed = false;
                if (ch != ',') {
                    rows.add(row);
                    row = new ArrayList<>();
                    if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n')
                        i++;
                }
            } else {
                if (closed || ch == '"')
                    throw new IllegalArgumentException("CSVの引用符形式が不正です。");
                field.append(ch);
            }
        }
        if (quoted)
            throw new IllegalArgumentException("CSVの引用符が閉じられていません。");
        if (field.length() > 0 || !row.isEmpty() || closed) {
            row.add(field.toString());
            rows.add(row);
        }
        return rows;
    }
}
