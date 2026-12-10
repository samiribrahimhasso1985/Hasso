using System.IO;
using System.Linq;
using NUnit.Framework;
using Sinjar.Core.Localization;

namespace Sinjar.Tests
{
    public class LocalizationTests
    {
        private static LocalizationFile LoadFile(string code)
        {
            var dir = ProjectPaths.Find(Path.Combine("Assets", "_Project", "Resources", "Localization"));
            var json = File.ReadAllText(Path.Combine(dir, code + ".json"));
            return new TestJsonSerializer().Deserialize<LocalizationFile>(json);
        }

        private static LocalizationService CreateService()
        {
            var service = new LocalizationService();
            service.LoadTable(LoadFile("ar"));
            service.LoadTable(LoadFile("en"));
            return service;
        }

        [Test]
        public void ShippedTables_Load_WithoutDuplicates()
        {
            var service = CreateService();
            Assert.IsTrue(service.HasTable(Language.Arabic));
            Assert.IsTrue(service.HasTable(Language.English));
        }

        [Test]
        public void ShippedTables_HaveIdenticalKeySets()
        {
            var service = CreateService();
            var ar = service.Keys(Language.Arabic).OrderBy(k => k).ToArray();
            var en = service.Keys(Language.English).OrderBy(k => k).ToArray();
            CollectionAssert.AreEquivalent(en, ar,
                "Missing in Arabic: " + string.Join(", ", en.Except(ar)) +
                " | Missing in English: " + string.Join(", ", ar.Except(en)));
        }

        [Test]
        public void ShippedTables_HaveNoEmptyValues()
        {
            foreach (var code in new[] { "ar", "en" })
                foreach (var e in LoadFile(code).entries)
                    Assert.IsFalse(string.IsNullOrWhiteSpace(e.value), code + ": empty value for " + e.key);
        }

        [Test]
        public void Get_ReturnsCurrentLanguage_AndRaisesEvent()
        {
            var service = CreateService();
            Language? raised = null;
            service.LanguageChanged += l => raised = l;

            Assert.AreEqual("The Secret of Sinjar", service.Get("game.title"));
            service.SetLanguage(Language.Arabic);
            Assert.AreEqual(Language.Arabic, raised);
            Assert.IsTrue(service.IsRightToLeft);
            Assert.AreEqual("سر جبال سنجار", service.Get("game.title"));
        }

        [Test]
        public void Get_FormatsArguments()
        {
            var service = CreateService();
            Assert.AreEqual("Active character: Saeed", service.Get("hud.active_character", "Saeed"));
        }

        [Test]
        public void Get_MissingKey_IsVisible_AndFallsBackToEnglish()
        {
            var service = new LocalizationService();
            var en = new LocalizationFile { language = "en" };
            en.entries.Add(new LocalizationEntry { key = "only.english", value = "Hello" });
            service.LoadTable(en);
            service.LoadTable(new LocalizationFile { language = "ar" });
            service.SetLanguage(Language.Arabic);

            Assert.AreEqual("Hello", service.Get("only.english"));
            Assert.AreEqual("#nope#", service.Get("nope"));
        }

        [Test]
        public void LoadTable_DuplicateKey_Throws()
        {
            var file = new LocalizationFile { language = "en" };
            file.entries.Add(new LocalizationEntry { key = "a", value = "1" });
            file.entries.Add(new LocalizationEntry { key = "a", value = "2" });
            Assert.Throws<System.ArgumentException>(() => new LocalizationService().LoadTable(file));
        }

        [Test]
        public void LanguageCodes_Parse()
        {
            Assert.IsTrue(LanguageInfo.TryParse("AR", out var l1));
            Assert.AreEqual(Language.Arabic, l1);
            Assert.IsFalse(LanguageInfo.TryParse("fr", out _));
        }
    }
}
