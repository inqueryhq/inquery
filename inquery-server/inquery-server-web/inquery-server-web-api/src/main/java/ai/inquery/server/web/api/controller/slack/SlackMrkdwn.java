package ai.inquery.server.web.api.controller.slack;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Converts the standard markdown the agents write into Slack mrkdwn right before
 * a message is posted. Slack shows headings, "**bold**", horizontal rules, table
 * pipes and the language tag of a code fence as literal text.
 */
public final class SlackMrkdwn {

    private static final Pattern FENCE = Pattern.compile("^\\s*```.*$");
    private static final Pattern HEADING = Pattern.compile("^\\s{0,3}#{1,6}\\s+(.+?)\\s*#*\\s*$");
    private static final Pattern RULE = Pattern.compile("^\\s{0,3}([-*_])(\\s*\\1){2,}\\s*$");
    private static final Pattern BULLET = Pattern.compile("^(\\s*)[-*+]\\s+(.*)$");
    private static final Pattern TABLE_ROW = Pattern.compile("^\\s*\\|.*\\|\\s*$");
    private static final Pattern TABLE_SEPARATOR = Pattern.compile("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$");
    // A span's body runs up to the next pair of markers and never past it, read
    // with possessive quantifiers: an unclosed marker gives up there instead of
    // rescanning the rest of the line (64,000 characters took 4.6 s), and no
    // backtracking stack builds up on a long body.
    private static final Pattern BOLD = span("\\*\\*", "*");
    private static final Pattern BOLD_UNDERSCORE = span("__", "_");
    private static final Pattern ITALIC = Pattern.compile("(?<![*\\w])\\*(?=\\S)([^*\\n]+?)(?<=\\S)\\*(?![*\\w])");
    private static final Pattern STRIKE = span("~~", "~");
    private static final Pattern LINK = Pattern.compile("(?<!!)\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)");
    private static final Pattern INLINE_CODE = Pattern.compile("`[^`\\n]+`");

    private SlackMrkdwn() {}

    /** marker, non-space, a body holding no doubled marker char, non-space, marker. */
    private static Pattern span(String marker, String ch) {
        String q = Pattern.quote(ch);
        return Pattern.compile(marker + "(?=\\S)(?!" + marker + ")([^" + ch + "\\n]*+(?:" + q + "(?!" + q + ")[^"
                + ch + "\\n]*+)*+)(?<=\\S)" + marker);
    }

    public static String convert(String markdown) {
        if (markdown == null || markdown.isEmpty()) return markdown;
        String[] lines = markdown.replace("\r\n", "\n").split("\n", -1);
        List<String> out = new ArrayList<>();
        boolean inCode = false;
        List<String> table = new ArrayList<>();

        for (String line : lines) {
            if (FENCE.matcher(line).matches()) {
                flushTable(table, out);
                // Slack prints the language tag ("```sql") as the first code line.
                out.add("```");
                inCode = !inCode;
                continue;
            }
            if (inCode) {
                out.add(line);
                continue;
            }
            if (TABLE_ROW.matcher(line).matches()) {
                table.add(line);
                continue;
            }
            flushTable(table, out);

            if (RULE.matcher(line).matches()) {
                continue;
            }
            Matcher h = HEADING.matcher(line);
            if (h.matches()) {
                out.add("*" + stripEmphasis(h.group(1)) + "*");
                continue;
            }
            Matcher b = BULLET.matcher(line);
            if (b.matches()) {
                out.add(b.group(1) + "• " + inline(b.group(2)));
                continue;
            }
            out.add(inline(line));
        }
        flushTable(table, out);
        return String.join("\n", out).replaceAll("\n{3,}", "\n\n").trim();
    }

    /** Inline rules applied outside inline code spans. */
    private static String inline(String text) {
        StringBuilder sb = new StringBuilder();
        Matcher code = INLINE_CODE.matcher(text);
        int last = 0;
        while (code.find()) {
            sb.append(inlinePlain(text.substring(last, code.start()))).append(code.group());
            last = code.end();
        }
        sb.append(inlinePlain(text.substring(last)));
        return sb.toString();
    }

    private static String inlinePlain(String s) {
        // Italic first (single *), then bold (** / __) becomes Slack's single *.
        s = ITALIC.matcher(s).replaceAll("_$1_");
        s = BOLD.matcher(s).replaceAll("*$1*");
        s = BOLD_UNDERSCORE.matcher(s).replaceAll("*$1*");
        s = STRIKE.matcher(s).replaceAll("~$1~");
        s = LINK.matcher(s).replaceAll("<$2|$1>");
        return s;
    }

    private static String stripEmphasis(String s) {
        return s.replaceAll("\\*\\*|__", "").replace("*", "");
    }

    /**
     * Columns a string takes in a monospace font. Hangul, CJK, full-width forms
     * and most emoji take two, so a table of Korean labels padded by
     * String.length() came out misaligned.
     */
    static int displayWidth(String text) {
        int width = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if ((cp >= 0x0300 && cp <= 0x036F) || (cp >= 0x200B && cp <= 0x200F) || (cp >= 0xFE00 && cp <= 0xFE0F)) {
                continue;
            }
            boolean wide = (cp >= 0x1100 && cp <= 0x115F)
                    || (cp >= 0x2E80 && cp <= 0xA4CF)
                    || (cp >= 0xAC00 && cp <= 0xD7A3)
                    || (cp >= 0xF900 && cp <= 0xFAFF)
                    || (cp >= 0xFE30 && cp <= 0xFE4F)
                    || (cp >= 0xFF00 && cp <= 0xFF60)
                    || (cp >= 0xFFE0 && cp <= 0xFFE6)
                    || (cp >= 0x1F300 && cp <= 0x1FAFF)
                    || (cp >= 0x20000 && cp <= 0x3FFFD);
            width += wide ? 2 : 1;
        }
        return width;
    }

    /** Slack has no tables: render the rows as an aligned monospace block. */
    private static void flushTable(List<String> table, List<String> out) {
        if (table.isEmpty()) return;
        List<String[]> rows = new ArrayList<>();
        for (String row : table) {
            if (TABLE_SEPARATOR.matcher(row).matches()) continue;
            String trimmed = row.trim();
            trimmed = trimmed.substring(1, trimmed.length() - 1);
            String[] cells = trimmed.split("\\|", -1);
            for (int i = 0; i < cells.length; i++) cells[i] = stripEmphasis(cells[i].trim()).replace("`", "");
            rows.add(cells);
        }
        int cols = rows.stream().mapToInt(r -> r.length).max().orElse(0);
        int[] width = new int[cols];
        for (String[] r : rows) for (int i = 0; i < r.length; i++) width[i] = Math.max(width[i], displayWidth(r[i]));
        out.add("```");
        for (String[] r : rows) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < cols; i++) {
                String cell = i < r.length ? r[i] : "";
                sb.append(cell).append(" ".repeat(width[i] - displayWidth(cell)));
                if (i < cols - 1) sb.append("  ");
            }
            out.add(sb.toString().stripTrailing());
        }
        out.add("```");
        table.clear();
    }
}
