using NUnit.Framework;
using Sinjar.Core.Localization;

namespace Sinjar.Tests
{
    public class ArabicShaperTests
    {
        [Test]
        public void Shape_Saeed_UsesInitialMedialFinalForms()
        {
            // س(initial) ع(medial) ي(medial) د(final)
            Assert.AreEqual("\uFEB3\uFECC\uFEF4\uFEAA", ArabicShaper.Shape("سعيد"));
        }

        [Test]
        public void ToVisual_ReversesForLeftToRightRendering()
        {
            Assert.AreEqual("\uFEAA\uFEF4\uFECC\uFEB3", ArabicShaper.ToVisual("سعيد"));
        }

        [Test]
        public void Shape_NonJoiningLetters_BreakTheWord()
        {
            // د and ا never join to the following letter, so every letter of "دار" is isolated.
            Assert.AreEqual("\uFEA9\uFE8D\uFEAD", ArabicShaper.Shape("دار"));
        }

        [Test]
        public void Shape_LamAlef_Ligatures()
        {
            Assert.AreEqual("\uFEFB", ArabicShaper.Shape("لا"));
            // سلام: س(initial) + لا(final ligature) + م(isolated)
            Assert.AreEqual("\uFEB3\uFEFC\uFEE1", ArabicShaper.Shape("سلام"));
            Assert.AreEqual("\uFEF7", ArabicShaper.Shape("لأ"));
        }

        [Test]
        public void Shape_Harakat_AreTransparent()
        {
            // مطّو : the shadda must not break the join between ط and و
            var shaped = ArabicShaper.Shape("مطّو");
            Assert.AreEqual("\uFEE3\uFEC4\u0651\uFEEE", shaped);
        }

        [Test]
        public void ToVisual_KeepsHarakatAfterTheirLetter()
        {
            // مطّو -> visual: و(final) ط(medial) + shadda, م(initial)  (shadda must follow ط, not precede it)
            Assert.AreEqual("\uFEEE\uFEC4\u0651\uFEE3", ArabicShaper.ToVisual("مطّو"));
            // جارٍ التحميل : tanween stays on ر and the space is preserved
            var visual = ArabicShaper.ToVisual("جارٍ ب");
            Assert.AreEqual("\uFE8F \uFEAD\u064D\uFE8E\uFE9F", visual);
        }

        [Test]
        public void Shape_KurdishLetters()
        {
            // گ initial, ی final
            Assert.AreEqual("\uFB94\uFBFD", ArabicShaper.Shape("گی"));
        }

        [Test]
        public void ToVisual_KeepsNumbersAndLatinLeftToRight()
        {
            var visual = ArabicShaper.ToVisual("سنجار 2014");
            Assert.IsTrue(visual.StartsWith("2014 "), visual);

            var mixed = ArabicShaper.ToVisual("لعبة Unity 6 جديدة");
            Assert.IsTrue(mixed.Contains("Unity 6"), mixed);
        }

        [Test]
        public void ToVisual_MirrorsBrackets()
        {
            // logical "(سعيد)" -> visual "(" + reversed + ")"
            Assert.AreEqual("(\uFEAA\uFEF4\uFECC\uFEB3)", ArabicShaper.ToVisual("(سعيد)"));
        }

        [Test]
        public void ToVisual_KeepsLineOrder()
        {
            var visual = ArabicShaper.ToVisual("سعيد\nمطّو");
            var lines = visual.Split('\n');
            Assert.AreEqual(2, lines.Length);
            Assert.AreEqual("\uFEAA\uFEF4\uFECC\uFEB3", lines[0]);
        }

        [Test]
        public void NonArabicText_IsUnchanged()
        {
            Assert.AreEqual("Saeed & Matou", ArabicShaper.ToVisual("Saeed & Matou"));
            Assert.AreEqual("", ArabicShaper.ToVisual(""));
            Assert.IsNull(ArabicShaper.ToVisual(null));
        }
    }
}
