using System.Collections.Generic;
using System.Text;

namespace Sinjar.Core.Localization
{
    /// <summary>
    /// Converts logical Arabic text into joined presentation forms and visual (left-to-right
    /// glyph) order, for text renderers that do no shaping (TextMeshPro on Unity 6.0).
    ///
    /// Supports: Arabic letters, Persian/Kurdish letters (پ چ ژ ڤ ک گ ی), lam-alef ligatures,
    /// transparent harakat, embedded Latin/digit runs kept left-to-right, bracket mirroring,
    /// and multiple lines (each line reordered independently).
    ///
    /// Known limitation: automatic word-wrap in the renderer happens AFTER reordering, so
    /// wrapped multi-line Arabic needs line breaking before shaping (handled in the UI layer
    /// in a later stage). Explicit '\n' line breaks work correctly.
    /// </summary>
    public static class ArabicShaper
    {
        // isolated, final, initial, medial (0 = form does not exist -> letter does not join forward)
        private static readonly Dictionary<char, char[]> Forms = new Dictionary<char, char[]>
        {
            { '\u0621', new[] { '\uFE80', '\0', '\0', '\0' } }, // ء
            { '\u0622', new[] { '\uFE81', '\uFE82', '\0', '\0' } }, // آ
            { '\u0623', new[] { '\uFE83', '\uFE84', '\0', '\0' } }, // أ
            { '\u0624', new[] { '\uFE85', '\uFE86', '\0', '\0' } }, // ؤ
            { '\u0625', new[] { '\uFE87', '\uFE88', '\0', '\0' } }, // إ
            { '\u0626', new[] { '\uFE89', '\uFE8A', '\uFE8B', '\uFE8C' } }, // ئ
            { '\u0627', new[] { '\uFE8D', '\uFE8E', '\0', '\0' } }, // ا
            { '\u0628', new[] { '\uFE8F', '\uFE90', '\uFE91', '\uFE92' } }, // ب
            { '\u0629', new[] { '\uFE93', '\uFE94', '\0', '\0' } }, // ة
            { '\u062A', new[] { '\uFE95', '\uFE96', '\uFE97', '\uFE98' } }, // ت
            { '\u062B', new[] { '\uFE99', '\uFE9A', '\uFE9B', '\uFE9C' } }, // ث
            { '\u062C', new[] { '\uFE9D', '\uFE9E', '\uFE9F', '\uFEA0' } }, // ج
            { '\u062D', new[] { '\uFEA1', '\uFEA2', '\uFEA3', '\uFEA4' } }, // ح
            { '\u062E', new[] { '\uFEA5', '\uFEA6', '\uFEA7', '\uFEA8' } }, // خ
            { '\u062F', new[] { '\uFEA9', '\uFEAA', '\0', '\0' } }, // د
            { '\u0630', new[] { '\uFEAB', '\uFEAC', '\0', '\0' } }, // ذ
            { '\u0631', new[] { '\uFEAD', '\uFEAE', '\0', '\0' } }, // ر
            { '\u0632', new[] { '\uFEAF', '\uFEB0', '\0', '\0' } }, // ز
            { '\u0633', new[] { '\uFEB1', '\uFEB2', '\uFEB3', '\uFEB4' } }, // س
            { '\u0634', new[] { '\uFEB5', '\uFEB6', '\uFEB7', '\uFEB8' } }, // ش
            { '\u0635', new[] { '\uFEB9', '\uFEBA', '\uFEBB', '\uFEBC' } }, // ص
            { '\u0636', new[] { '\uFEBD', '\uFEBE', '\uFEBF', '\uFEC0' } }, // ض
            { '\u0637', new[] { '\uFEC1', '\uFEC2', '\uFEC3', '\uFEC4' } }, // ط
            { '\u0638', new[] { '\uFEC5', '\uFEC6', '\uFEC7', '\uFEC8' } }, // ظ
            { '\u0639', new[] { '\uFEC9', '\uFECA', '\uFECB', '\uFECC' } }, // ع
            { '\u063A', new[] { '\uFECD', '\uFECE', '\uFECF', '\uFED0' } }, // غ
            { '\u0640', new[] { '\u0640', '\u0640', '\u0640', '\u0640' } }, // ـ tatweel
            { '\u0641', new[] { '\uFED1', '\uFED2', '\uFED3', '\uFED4' } }, // ف
            { '\u0642', new[] { '\uFED5', '\uFED6', '\uFED7', '\uFED8' } }, // ق
            { '\u0643', new[] { '\uFED9', '\uFEDA', '\uFEDB', '\uFEDC' } }, // ك
            { '\u0644', new[] { '\uFEDD', '\uFEDE', '\uFEDF', '\uFEE0' } }, // ل
            { '\u0645', new[] { '\uFEE1', '\uFEE2', '\uFEE3', '\uFEE4' } }, // م
            { '\u0646', new[] { '\uFEE5', '\uFEE6', '\uFEE7', '\uFEE8' } }, // ن
            { '\u0647', new[] { '\uFEE9', '\uFEEA', '\uFEEB', '\uFEEC' } }, // ه
            { '\u0648', new[] { '\uFEED', '\uFEEE', '\0', '\0' } }, // و
            { '\u0649', new[] { '\uFEEF', '\uFEF0', '\0', '\0' } }, // ى
            { '\u064A', new[] { '\uFEF1', '\uFEF2', '\uFEF3', '\uFEF4' } }, // ي
            { '\u067E', new[] { '\uFB56', '\uFB57', '\uFB58', '\uFB59' } }, // پ
            { '\u0686', new[] { '\uFB7A', '\uFB7B', '\uFB7C', '\uFB7D' } }, // چ
            { '\u0698', new[] { '\uFB8A', '\uFB8B', '\0', '\0' } }, // ژ
            { '\u06A4', new[] { '\uFB6A', '\uFB6B', '\uFB6C', '\uFB6D' } }, // ڤ
            { '\u06A9', new[] { '\uFB8E', '\uFB8F', '\uFB90', '\uFB91' } }, // ک
            { '\u06AF', new[] { '\uFB92', '\uFB93', '\uFB94', '\uFB95' } }, // گ
            { '\u06CC', new[] { '\uFBFC', '\uFBFD', '\uFBFE', '\uFBFF' } }, // ی
        };

        // lam + alef variant -> (isolated, final) ligature
        private static readonly Dictionary<char, char[]> LamAlef = new Dictionary<char, char[]>
        {
            { '\u0622', new[] { '\uFEF5', '\uFEF6' } },
            { '\u0623', new[] { '\uFEF7', '\uFEF8' } },
            { '\u0625', new[] { '\uFEF9', '\uFEFA' } },
            { '\u0627', new[] { '\uFEFB', '\uFEFC' } },
        };

        private const char Lam = '\u0644';

        public static bool IsHaraka(char c) =>
            (c >= '\u064B' && c <= '\u065F') || c == '\u0670';

        public static bool IsArabicLetter(char c) => Forms.ContainsKey(c);

        /// <summary>True for any char that should flow right-to-left.</summary>
        public static bool IsRtl(char c) =>
            (c >= '\u0600' && c <= '\u06FF' && !IsArabicDigit(c)) ||
            (c >= '\u0750' && c <= '\u077F') ||
            (c >= '\uFB50' && c <= '\uFDFF') ||
            (c >= '\uFE70' && c <= '\uFEFF');

        private static bool IsArabicDigit(char c) =>
            (c >= '\u0660' && c <= '\u0669') || (c >= '\u06F0' && c <= '\u06F9');

        private static bool IsLtr(char c) => char.IsLetterOrDigit(c) && !IsRtl(c);

        public static bool ContainsArabic(string text)
        {
            if (string.IsNullOrEmpty(text)) return false;
            foreach (var c in text) if (IsRtl(c)) return true;
            return false;
        }

        private static bool CanJoinForward(char c) =>
            Forms.TryGetValue(c, out var f) && f[2] != '\0';

        /// <summary>Step 1: replace letters with contextual presentation forms (logical order kept).</summary>
        public static string Shape(string text)
        {
            if (string.IsNullOrEmpty(text) || !ContainsArabic(text)) return text;

            var sb = new StringBuilder(text.Length);
            int n = text.Length;
            for (int i = 0; i < n; i++)
            {
                char c = text[i];
                if (!Forms.ContainsKey(c)) { sb.Append(c); continue; }

                int prev = PrevLetterIndex(text, i);
                bool joinsPrev = prev >= 0 && CanJoinForward(text[prev]);

                // lam-alef ligature
                if (c == Lam)
                {
                    int next = NextLetterIndex(text, i);
                    if (next >= 0 && LamAlef.TryGetValue(text[next], out var lig))
                    {
                        sb.Append(joinsPrev ? lig[1] : lig[0]);
                        // keep harakat that sat between lam and alef
                        for (int k = i + 1; k < next; k++) sb.Append(text[k]);
                        i = next;
                        continue;
                    }
                }

                int nextIdx = NextLetterIndex(text, i);
                bool joinsNext = CanJoinForward(c) && nextIdx >= 0 && Forms.ContainsKey(text[nextIdx]);

                var forms = Forms[c];
                char shaped;
                if (joinsPrev && joinsNext) shaped = forms[3];
                else if (joinsPrev) shaped = forms[1];
                else if (joinsNext) shaped = forms[2];
                else shaped = forms[0];
                sb.Append(shaped == '\0' ? forms[0] : shaped);
            }
            return sb.ToString();
        }

        private static int PrevLetterIndex(string s, int i)
        {
            for (int k = i - 1; k >= 0; k--)
            {
                if (IsHaraka(s[k])) continue;
                return Forms.ContainsKey(s[k]) ? k : -1;
            }
            return -1;
        }

        private static int NextLetterIndex(string s, int i)
        {
            for (int k = i + 1; k < s.Length; k++)
            {
                if (IsHaraka(s[k])) continue;
                return Forms.ContainsKey(s[k]) ? k : -1;
            }
            return -1;
        }

        /// <summary>Shape + reorder for display. Lines are processed independently.</summary>
        public static string ToVisual(string text)
        {
            if (string.IsNullOrEmpty(text) || !ContainsArabic(text)) return text;
            var lines = text.Split('\n');
            for (int i = 0; i < lines.Length; i++) lines[i] = ReorderLine(Shape(lines[i]));
            return string.Join("\n", lines);
        }

        private enum Dir { Rtl, Ltr, Neutral }

        /// <summary>
        /// Simplified bidi for an RTL paragraph: LTR runs (Latin/digits, plus neutrals strictly
        /// between two LTR chars) keep their order; everything else is reversed with brackets mirrored.
        /// </summary>
        private static string ReorderLine(string line)
        {
            if (line.Length == 0) return line;

            var dirs = new Dir[line.Length];
            for (int i = 0; i < line.Length; i++)
            {
                char c = line[i];
                dirs[i] = IsRtl(c) ? Dir.Rtl : IsLtr(c) ? Dir.Ltr : Dir.Neutral;
            }

            // Resolve neutrals: LTR only when surrounded by LTR on both sides; otherwise RTL (base).
            for (int i = 0; i < line.Length; i++)
            {
                if (dirs[i] != Dir.Neutral) continue;
                int j = i;
                while (j < line.Length && dirs[j] == Dir.Neutral) j++;
                Dir before = i > 0 ? dirs[i - 1] : Dir.Rtl;
                Dir after = j < line.Length ? dirs[j] : Dir.Rtl;
                Dir resolved = before == Dir.Ltr && after == Dir.Ltr ? Dir.Ltr : Dir.Rtl;
                for (int k = i; k < j; k++) dirs[k] = resolved;
                i = j - 1;
            }

            // Split into runs, then emit runs in reverse order.
            var runs = new List<(int start, int length, Dir dir)>();
            int runStart = 0;
            for (int i = 1; i <= line.Length; i++)
            {
                if (i == line.Length || dirs[i] != dirs[runStart])
                {
                    runs.Add((runStart, i - runStart, dirs[runStart]));
                    runStart = i;
                }
            }

            var sb = new StringBuilder(line.Length);
            for (int r = runs.Count - 1; r >= 0; r--)
            {
                var (start, length, dir) = runs[r];
                if (dir == Dir.Ltr)
                {
                    sb.Append(line, start, length);
                }
                else
                {
                    // Reverse by cluster (base letter + its harakat), so diacritics stay after
                    // the letter they belong to: renderers attach a mark to the preceding glyph.
                    int end = start + length;
                    while (end > start)
                    {
                        int clusterStart = end - 1;
                        while (clusterStart > start && IsHaraka(line[clusterStart])) clusterStart--;
                        for (int k = clusterStart; k < end; k++) sb.Append(Mirror(line[k]));
                        end = clusterStart;
                    }
                }
            }
            return sb.ToString();
        }

        private static char Mirror(char c)
        {
            switch (c)
            {
                case '(': return ')';
                case ')': return '(';
                case '[': return ']';
                case ']': return '[';
                case '{': return '}';
                case '}': return '{';
                case '<': return '>';
                case '>': return '<';
                case '\u00AB': return '\u00BB';
                case '\u00BB': return '\u00AB';
                default: return c;
            }
        }
    }
}
