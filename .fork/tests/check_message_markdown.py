#!/usr/bin/env python3
"""Run the production Markdown stage on its real CommonMark dependencies."""
from pathlib import Path
import json
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
group = next(line[3:] for line in Path('/proc/self/cgroup').read_text().splitlines() if line.startswith('0::'))
control = Path('/sys/fs/cgroup') / group.lstrip('/')
limit = (control / 'memory.max').read_text().strip()
if limit == 'max' or not 0 < int(limit) <= 4294967296 or (control / 'memory.swap.max').read_text().strip() != '0':
    raise SystemExit('Run with verified process-tree MemoryMax <= 4 GiB and swap 0.')
cache = Path(os.environ.get('GRADLE_USER_HOME', str(Path.home() / '.gradle'))) / 'caches'
classpath = []
for artifact in ('commonmark', 'commonmark-ext-gfm-tables', 'commonmark-ext-gfm-strikethrough'):
    candidates = sorted(cache.glob('modules-2/files-2.1/*/' + artifact + '/0.13.0/*/*.jar'))
    if not candidates:
        candidates = sorted(cache.glob('*/transforms/*/transformed/jetified-' + artifact + '-0.13.0.jar'))
    if not candidates:
        raise SystemExit('Missing cached CommonMark 0.13.0 dependency: ' + artifact)
    classpath.append(str(candidates[0]))
source = (ROOT / 'TMessagesProj/src/main/java/org/unigram/android/settings/UnigramMessageFormatting.java').read_text()


def method(signature, contents=source):
    start = contents.index(signature)
    opening = contents.index('{', start)
    depth = 1
    end = opening + 1
    while depth:
        depth += (contents[end] == '{') - (contents[end] == '}')
        end += 1
    return contents[start:end]


fields = source[source.index('private static final Parser'):source.index('private UnigramMessageFormatting()')]
code = '''import java.util.Arrays;
import java.util.List;
import org.commonmark.node.*;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
class MarkdownCheck {
''' + fields + '\n'.join(method(name) for name in (
    'private static boolean structured(', 'private static boolean bounded(', 'private static String markdownHtml(',
    'private static String rowSeparator('))
code += '''
static final class TL_iv {
    static class PageBlock { }
    static class pageBlockParagraph extends PageBlock { }
    static class pageBlockPreformatted extends PageBlock { }
    static class pageBlockBlockquote extends PageBlock { }
    static class pageBlockPullquote extends PageBlock { }
    static class pageBlockTable extends PageBlock { }
    static class pageBlockDetails extends PageBlock { }
    static class pageBlockDivider extends PageBlock { }
    static class pageBlockFooter extends PageBlock { }
    static class pageBlockTitle extends PageBlock { }
    static class pageBlockSubtitle extends PageBlock { }
    static class pageBlockHeader extends PageBlock { }
    static class pageBlockSubheader extends PageBlock { }
    static class pageBlockHeading1 extends PageBlock { }
    static class pageBlockHeading2 extends PageBlock { }
    static class pageBlockHeading3 extends PageBlock { }
    static class pageBlockHeading4 extends PageBlock { }
    static class pageBlockHeading5 extends PageBlock { }
    static class pageBlockHeading6 extends PageBlock { }
    static class pageBlockPhoto extends PageBlock { }
}
static final class BlockRow { TL_iv.PageBlock block; Object media; List<Object> medias; }
''' + method('public static boolean canConvert(')
sender = (ROOT / 'TMessagesProj/src/main/java/org/telegram/ui/iv/RichEditor.java').read_text()
code += '''
static final class SendCheck {
    boolean locked, automatic, pending, within;
    int prompts, conversions;
    final ListView listView = new ListView();
    boolean isSendLocked() { return locked; }
    boolean shouldAutoConvert() { return automatic; }
    void showConversionSheet() { prompts++; }
    final class ListView {
        boolean hasPendingUploads() { return pending; }
        boolean isWithinLimits() { return within; }
        void convertToSimple() { conversions++; locked = false; }
    }
''' + method('private boolean prepareSimpleSend(', sender) + '\n}\n'
report = json.loads((ROOT.parent / 'nx-shared/vectors/message-report.v1.json').read_text())
cases = [
    ('plain', 'ordinary text\nsecond line', None, []),
    ('heading-inline', '# Report\n\n**bold** and *italic* and ~~old~~', ['<h1>Report</h1>', '<strong>bold</strong>', '<em>italic</em>', '<del>old</del>'], []),
    ('table', '| Name | Qty |\n| --- | --- |\n| Фреза | 20 ₽ |', ['<table>', '<th>Name</th>', 'Фреза', '20 ₽'], []),
    ('report', report['markdown'], ['<h1>Отчёт по продажам за август</h1>', '1 240 000 ₽', '3 480 000 ₽', '890 000 ₽', 'Иванова', 'Петров', 'Сидорова', '<blockquote>', '<code class="language-bash">', 'https://example.com/dashboard'], []),
    ('code', '```bash\n# literal **stars**\nnpm run report -- --month=08\n```', ['<pre><code class="language-bash">', '# literal **stars**', 'npm run report -- --month=08'], ['<strong>']),
    ('link-emoji', '😀 [аналитика](https://example.com/dashboard)', ['😀', '<a href="https://example.com/dashboard">аналитика</a>'], []),
    ('image', '![Chart](https://example.com/chart.png)', ['<a href="https://example.com/chart.png">Chart</a>'], ['<img']),
    ('nested-list', '- One\n  - Nested\n- Two', ['<ul>', 'Nested', 'Two'], []),
    ('quote', '> **Quote**\n> line', ['<blockquote>', '<strong>Quote</strong>', 'line'], []),
    ('raw-html', '<script>alert(1)</script>', ['&lt;script&gt;'], ['<script>']),
    ('deep', '> ' * 100 + 'nested', None, []),
]
code += '\npublic static void main(String[] args) { String html;\n'
for name, text, wanted, unwanted in cases:
    code += 'html = markdownHtml(' + json.dumps(text, ensure_ascii=True) + ');\n'
    if wanted is None:
        code += 'if (html != null) throw new AssertionError(' + json.dumps(name) + ');\n'
    else:
        code += 'if (html == null) throw new AssertionError(' + json.dumps(name) + ');\n'
        for value in wanted:
            code += 'if (!html.contains(' + json.dumps(value, ensure_ascii=True) + ')) throw new AssertionError(' + json.dumps(name) + ' + html);\n'
        for value in unwanted:
            code += 'if (html.contains(' + json.dumps(value, ensure_ascii=True) + ')) throw new AssertionError(' + json.dumps(name) + ' + html);\n'
for previous, current, markdown, expected in (
        (0, 0, True, '\n\n'), (0, 1, True, '\n\n'), (1, 0, True, '\n\n'),
        (1, 2, True, '\n'), (2, 1, True, '\n'), (0, 0, False, '\n')):
    code += 'if (!rowSeparator(' + f'{previous}, {current}, {str(markdown).lower()}' + ').equals(' + json.dumps(expected) + ')) throw new AssertionError("paragraph/list spacing");\n'
code += '''
BlockRow content = new BlockRow();
content.block = new TL_iv.pageBlockTable();
if (!canConvert(List.of(content))) throw new AssertionError("table conversion");
content.media = new Object();
if (canConvert(List.of(content))) throw new AssertionError("pending attachment conversion");
content.media = null;
content.medias = List.of(new Object());
if (canConvert(List.of(content))) throw new AssertionError("grouped attachment conversion");
content.medias = null;
content.block = new TL_iv.pageBlockPhoto();
if (canConvert(List.of(content))) throw new AssertionError("photo conversion");
content.block = new TL_iv.PageBlock();
if (canConvert(List.of(content))) throw new AssertionError("unknown block conversion");
if (canConvert(null) || canConvert(List.of())) throw new AssertionError("empty conversion");
for (int state = 0; state != 16; state++) {
    SendCheck send = new SendCheck();
    send.locked = (state & 1) != 0;
    send.automatic = (state & 2) != 0;
    send.pending = (state & 4) != 0;
    send.within = (state & 8) != 0;
    boolean convert = send.locked && send.automatic && !send.pending && send.within;
    boolean ready = !send.locked || convert;
    int prompts = send.locked && !send.automatic ? 1 : 0;
    if (send.prepareSimpleSend() != ready || send.prompts != prompts || send.conversions != (convert ? 1 : 0)) {
        throw new AssertionError("send conversion gate " + state);
    }
    if (convert && (!send.prepareSimpleSend() || send.conversions != 1 || send.prompts != 0)) {
        throw new AssertionError("converted message must continue without a prompt or second conversion");
    }
}
System.out.println("PASS: 11 Markdown cases, 6 spacing cases, 16 send gates and attachment/unknown-block rejection"); }}
'''
with tempfile.TemporaryDirectory(prefix='unigram-message-markdown-') as directory:
    target = Path(directory)
    (target / 'MarkdownCheck.java').write_text(code)
    jdk = Path(os.environ['JAVA_HOME']) / 'bin'
    subprocess.run([str(jdk / 'javac'), '-J-Xmx256m', '-J-XX:ActiveProcessorCount=1', '--release', '17',
                    '-classpath', os.pathsep.join(classpath), '-d', directory, str(target / 'MarkdownCheck.java')], check=True)
    subprocess.run([str(jdk / 'java'), '-Xmx128m', '-XX:ActiveProcessorCount=1', '-classpath',
                    os.pathsep.join([directory, *classpath]), 'MarkdownCheck'], check=True)
