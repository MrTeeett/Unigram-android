package org.unigram.android.settings;

import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;

import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.Document;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.unigram.shared.contracts.UnigramMessageTable;
import org.telegram.utils.code.highlight.CodeHighlighting;
import org.telegram.messenger.FileLog;
import org.telegram.tgnet.tl.TL_iv;
import org.telegram.tlgen.*;
import org.telegram.ui.Components.QuoteSpan;
import org.telegram.ui.Components.TextStyleSpan;
import org.telegram.ui.iv.BlockRow;
import org.telegram.ui.iv.MathSpan;
import org.telegram.ui.iv.RichHtml;
import org.telegram.ui.iv.RichMessageConvert;
import org.telegram.ui.iv.RichTextStyle;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class UnigramMessageFormatting {
    private static final Parser PARSER = Parser.builder().extensions(Arrays.asList(
            TablesExtension.create(), StrikethroughExtension.create())).build();
    private static final HtmlRenderer HTML = HtmlRenderer.builder().extensions(Arrays.asList(
            TablesExtension.create(), StrikethroughExtension.create())).escapeHtml(true).build();
    private UnigramMessageFormatting() { }

    private static boolean plain(TL_iv.RichText text) {
        if (text == null || text instanceof TL_iv.textEmpty || text instanceof TL_iv.textPlain) return true;
        if (!(text instanceof TL_iv.textConcat)) return false;
        for (TL_iv.RichText part : ((TL_iv.textConcat) text).texts) if (!plain(part)) return false;
        return true;
    }

    private static boolean structured(Node node) {
        if (!(node instanceof Document || node instanceof Paragraph || node instanceof Text || node instanceof SoftLineBreak)) return true;
        for (Node child = node.getFirstChild(); child != null; child = child.getNext()) if (structured(child)) return true;
        return false;
    }

    private static boolean bounded(Node root) {
        Node node = root;
        int depth = 0;
        while (true) {
            if (depth > 32) return false;
            if (node.getFirstChild() != null) {
                node = node.getFirstChild();
                depth++;
                continue;
            }
            while (node != root && node.getNext() == null) {
                node = node.getParent();
                depth--;
            }
            if (node == root) return true;
            node = node.getNext();
        }
    }

    private static String markdownHtml(String source) {
        Node document = PARSER.parse(source);
        if (!structured(document) || !bounded(document)) return null;
        document.accept(new AbstractVisitor() {
            @Override public void visit(Image image) {
                Link link = new Link(image.getDestination(), image.getTitle());
                while (image.getFirstChild() != null) link.appendChild(image.getFirstChild());
                if (link.getFirstChild() == null) link.appendChild(new Text(image.getDestination()));
                image.insertBefore(link);
                image.unlink();
            }
        });
        return HTML.render(document);
    }

    public static CharSequence markdown(CharSequence source) {
        if (source == null || source.length() == 0 || source.length() > 32768) return null;
        if (source instanceof Spanned) {
            Spanned formatted = (Spanned) source;
            if (formatted.getSpans(0, source.length(), CodeHighlighting.Span.class).length > 0
                    || formatted.getSpans(0, source.length(), QuoteSpan.class).length > 0) return null;
        }
        if (!plain(RichTextStyle.fromSpannable(source))) return null;
        try {
            String html = markdownHtml(source.toString());
            if (html == null) return null;
            HashMap<Long, TL_iv.RichText> authors = new HashMap<>();
            List<BlockRow> rows = RichHtml.parse(html, authors);
            if (rows == null || rows.isEmpty() || rows.size() > 500) return null;
            for (BlockRow row : rows) if (row.level > 16 || row.quoteIds.size() > 16) return null;
            CharSequence result = toSimple(rows, authors, true);
            if (result.length() == 0 || result.length() > 32768) return null;
            int lines = 1;
            for (int i = 0; i < result.length(); i++) if (result.charAt(i) == '\n' && ++lines > 500) return null;
            return result;
        } catch (RuntimeException invalid) {
            FileLog.e(invalid);
            return null;
        }
    }

    private static CharSequence bold(CharSequence text) {
        SpannableStringBuilder result = new SpannableStringBuilder(text == null ? "" : text);
        if (result.length() > 0) {
            TextStyleSpan.TextStyleRun run = new TextStyleSpan.TextStyleRun();
            run.flags = TextStyleSpan.FLAG_STYLE_BOLD;
            result.setSpan(new TextStyleSpan(run), 0, result.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return result;
    }

    private static String column(int index) {
        return UnigramGhostSettings.label("Столбец ", "Column ") + (index + 1);
    }

    private static CharSequence table(TL_iv.pageBlockTable table, boolean inQuote) {
        SpannableStringBuilder result = new SpannableStringBuilder();
        CharSequence title = RichTextStyle.toSimpleSpannable(table.title, table);
        if (!TextUtils.isEmpty(title)) result.append(bold(title)).append('\n');
        if (table.rows == null || table.rows.isEmpty()) return result;
        List<TLGen_PageTableCell> first = table.rows.get(0).cells;
        boolean header = first != null && !first.isEmpty();
        if (first != null) for (TLGen_PageTableCell cell : first) header &= cell.header;
        boolean canGrid = !inQuote, spanned = false;
        ArrayList<List<String>> values = new ArrayList<>();
        for (TLGen_PageTableRow row : table.rows) {
            ArrayList<String> cells = new ArrayList<>();
            for (TLGen_PageTableCell cell : row.cells) {
                spanned |= cell.colspan > 1 || cell.rowspan > 1;
                canGrid &= plain(cell.text);
                cells.add(RichTextStyle.plainOf(cell.text));
            }
            values.add(cells);
        }
        String grid = canGrid && !spanned ? UnigramMessageTable.grid(values, header) : null;
        if (grid != null) {
            int start = result.length();
            result.append(grid);
            result.setSpan(new CodeHighlighting.Span(true, 0, null, "", grid),
                    start, result.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            return result;
        }
        header &= !spanned && table.rows.size() > 1;
        long labelBudget = 0;
        for (int r = header ? 1 : 0; r < table.rows.size(); r++) {
            for (int c = 0; c < table.rows.get(r).cells.size(); c++) {
                labelBudget += header && c < first.size() ? values.get(0).get(c).length() : column(c).length();
            }
        }
        boolean compact = labelBudget > 32768;
        if (compact) {
            for (int c = 0; c < first.size(); c++) {
                if (c > 0) result.append('\n');
                result.append((c + 1) + ": ");
                result.append(bold(header ? RichTextStyle.toSimpleSpannable(first.get(c).text, table) : column(c)));
            }
            result.append("\n\n");
        }
        boolean card = false;
        for (int r = header ? 1 : 0; r < table.rows.size(); r++) {
            if (card) result.append("\n\n");
            card = true;
            List<TLGen_PageTableCell> cells = table.rows.get(r).cells;
            for (int c = 0; c < cells.size(); c++) {
                if (c > 0) result.append('\n');
                CharSequence label = compact ? String.valueOf(c + 1) : header && c < first.size()
                        ? RichTextStyle.toSimpleSpannable(first.get(c).text, table) : column(c);
                if (TextUtils.isEmpty(label)) label = column(c);
                result.append(bold(new SpannableStringBuilder(label).append(": ")));
                CharSequence text = RichTextStyle.toSimpleSpannable(cells.get(c).text, table);
                if (TextUtils.isEmpty(text)) text = "—";
                result.append(c == 0 ? bold(text) : text);
            }
        }
        return result;
    }

    private static CharSequence leaf(BlockRow row, boolean inQuote) {
        if (row.detailsEnd || row.block == null) return "";
        CharSequence text;
        if (row.block instanceof TL_iv.pageBlockTable) {
            text = table((TL_iv.pageBlockTable) row.block, inQuote);
        } else if (inQuote && row.block instanceof TL_iv.pageBlockPreformatted) {
            text = RichTextStyle.toSimpleSpannable(row.block.text, row.block);
        } else if (inQuote && (row.block instanceof TL_iv.pageBlockBlockquote || row.block instanceof TL_iv.pageBlockPullquote)) {
            SpannableStringBuilder quoted = new SpannableStringBuilder(RichTextStyle.toSimpleSpannable(row.block.text, row.block));
            TL_iv.RichText caption = row.block instanceof TL_iv.pageBlockBlockquote
                    ? ((TL_iv.pageBlockBlockquote) row.block).caption : ((TL_iv.pageBlockPullquote) row.block).caption;
            if (!RichTextStyle.plainOf(caption).isEmpty()) quoted.append("\n— ").append(RichTextStyle.toSimpleSpannable(caption, row.block));
            text = quoted;
        } else if (row.block instanceof TL_iv.pageBlockDetails) {
            text = bold(RichTextStyle.toSimpleSpannable(((TL_iv.pageBlockDetails) row.block).title, row.block));
        } else {
            text = RichMessageConvert.blocksToCharSequence(Collections.singletonList(row.block));
        }
        if (row.level <= 0 || TextUtils.isEmpty(text)) return text;
        String prefix = row.checkbox ? row.checked ? "☑ " : "☐ " : row.num > 0 ? row.num + ". " : "• ";
        SpannableStringBuilder indented = new SpannableStringBuilder();
        for (int i = 1; i < row.level; i++) indented.append("  ");
        return indented.append(prefix).append(text);
    }

    public static CharSequence toSimple(List<BlockRow> rows, Map<Long, TL_iv.RichText> authors) {
        return toSimple(rows, authors, false);
    }

    private static String rowSeparator(int previousLevel, int level, boolean markdown) {
        return markdown && (previousLevel == 0 || level == 0) ? "\n\n" : "\n";
    }

    public static boolean canConvert(List<BlockRow> rows) {
        if (rows == null || rows.isEmpty()) return false;
        for (BlockRow row : rows) {
            if (row == null || row.media != null || row.medias != null && !row.medias.isEmpty()) return false;
            TL_iv.PageBlock block = row.block;
            if (!(block instanceof TL_iv.pageBlockParagraph || block instanceof TL_iv.pageBlockPreformatted
                    || block instanceof TL_iv.pageBlockBlockquote || block instanceof TL_iv.pageBlockPullquote
                    || block instanceof TL_iv.pageBlockTable || block instanceof TL_iv.pageBlockDetails
                    || block instanceof TL_iv.pageBlockDivider || block instanceof TL_iv.pageBlockFooter
                    || block instanceof TL_iv.pageBlockTitle || block instanceof TL_iv.pageBlockSubtitle
                    || block instanceof TL_iv.pageBlockHeader || block instanceof TL_iv.pageBlockSubheader
                    || block instanceof TL_iv.pageBlockHeading1 || block instanceof TL_iv.pageBlockHeading2
                    || block instanceof TL_iv.pageBlockHeading3 || block instanceof TL_iv.pageBlockHeading4
                    || block instanceof TL_iv.pageBlockHeading5 || block instanceof TL_iv.pageBlockHeading6)) return false;
        }
        return true;
    }

    private static CharSequence toSimple(List<BlockRow> rows, Map<Long, TL_iv.RichText> authors, boolean markdown) {
        SpannableStringBuilder result = new SpannableStringBuilder();
        int previousLevel = 0;
        for (int i = 0; rows != null && i < rows.size();) {
            BlockRow row = rows.get(i);
            CharSequence text;
            if (!row.quoteIds.isEmpty()) {
                long id = row.quoteIds.get(0);
                SpannableStringBuilder quoted = new SpannableStringBuilder();
                int quoteLevel = 0;
                do {
                    BlockRow child = rows.get(i++);
                    CharSequence line = leaf(child, true);
                    if (quoted.length() > 0) quoted.append(rowSeparator(quoteLevel, child.level, markdown));
                    quoted.append(line);
                    quoteLevel = child.level;
                } while (i < rows.size() && !rows.get(i).quoteIds.isEmpty() && rows.get(i).quoteIds.get(0) == id);
                TL_iv.RichText author = authors == null ? null : authors.get(id);
                if (author != null && !RichTextStyle.plainOf(author).isEmpty()) {
                    quoted.append("\n— ").append(RichTextStyle.toSimpleSpannable(author, null));
                }
                for (QuoteSpan span : quoted.getSpans(0, quoted.length(), QuoteSpan.class)) quoted.removeSpan(span);
                if (quoted.length() > 0) QuoteSpan.putQuote(quoted, 0, quoted.length(), false);
                text = quoted;
            } else {
                text = leaf(row, false);
                i++;
            }
            if (TextUtils.isEmpty(text) && row.detailsEnd) continue;
            if (result.length() > 0) result.append(rowSeparator(previousLevel, row.level, markdown));
            result.append(text);
            previousLevel = rows.get(i - 1).level;
        }
        MathSpan[] math = result.getSpans(0, result.length(), MathSpan.class);
        Arrays.sort(math, (a, b) -> Integer.compare(result.getSpanStart(b), result.getSpanStart(a)));
        for (MathSpan span : math) {
            int start = result.getSpanStart(span), end = result.getSpanEnd(span);
            result.removeSpan(span);
            if (start >= 0 && end >= start) result.replace(start, end, span.source == null ? "" : span.source);
        }
        RichTextStyle.setStyle(result, 0, result.length(), RichTextStyle.MARKED, false);
        RichTextStyle.setStyle(result, 0, result.length(), RichTextStyle.SUBSCRIPT, false);
        RichTextStyle.setStyle(result, 0, result.length(), RichTextStyle.SUPERSCRIPT, false);
        return result;
    }
}
