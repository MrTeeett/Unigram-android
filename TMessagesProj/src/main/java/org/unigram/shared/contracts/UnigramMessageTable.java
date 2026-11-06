package org.unigram.shared.contracts;

import java.util.List;

public final class UnigramMessageTable {
    public static final int COLUMNS = 36;
    private UnigramMessageTable() { }

    private static boolean fixedWidth(char c) {
        return c >= 0x20 && c <= 0x7e
                || c >= 0xa0 && c <= 0x24f && c != 0xad
                || c >= 0x370 && c <= 0x52f
                || c >= 0x2010 && c <= 0x2027
                || c >= 0x20a0 && c <= 0x20cf;
    }

    public static String grid(List<? extends List<String>> rows, boolean header) {
        if (rows == null || rows.isEmpty() || rows.size() > 200 || rows.get(0) == null) return null;
        int count = rows.get(0).size();
        if (count == 0 || count > 20 || rows.size() * count > 2000) return null;
        int[] widths = new int[count];
        java.util.Arrays.fill(widths, 1);
        for (List<String> row : rows) {
            if (row == null || row.size() != count) return null;
            for (int c = 0; c < count; c++) {
                String text = row.get(c);
                if (text == null || text.length() > COLUMNS) return null;
                for (int i = 0; i < text.length(); i++) if (!fixedWidth(text.charAt(i))) return null;
                widths[c] = Math.max(widths[c], text.length());
            }
        }
        int total = 3 * (count - 1);
        for (int width : widths) total += width;
        if (total > COLUMNS) return null;
        StringBuilder out = new StringBuilder();
        for (int r = 0; r < rows.size(); r++) {
            if (r > 0) out.append('\n');
            for (int c = 0; c < count; c++) {
                if (c > 0) out.append(" | ");
                String text = rows.get(r).get(c);
                out.append(text);
                if (c + 1 < count) for (int i = text.length(); i < widths[c]; i++) out.append(' ');
            }
            if (r == 0 && header) {
                out.append('\n');
                for (int c = 0; c < count; c++) {
                    if (c > 0) out.append("-+-");
                    for (int i = 0; i < widths[c]; i++) out.append('-');
                }
            }
        }
        return out.toString();
    }
}
