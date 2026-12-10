using System;
using NUnit.Framework;
using Sinjar.Core.Save;

namespace Sinjar.Tests
{
    public class SaveServiceTests
    {
        private MemorySaveStorage _storage;
        private SaveService _service;

        [SetUp]
        public void SetUp()
        {
            _storage = new MemorySaveStorage();
            _service = new SaveService(_storage, new TestJsonSerializer(), () => new DateTime(2026, 1, 1, 0, 0, 0, DateTimeKind.Utc));
        }

        private static SaveData Sample()
        {
            var d = new SaveData { sceneId = "Sandbox", checkpointId = "cp_01", activeCharacter = "Matou", playTimeSeconds = 12.5f };
            d.saeed.posX = 1; d.saeed.posY = 2; d.saeed.posZ = 3;
            d.matou.rotationY = 90;
            d.inventory.Add("water_bottle");
            d.SetFlag("met_grandmother", true);
            d.missions.Add(new MissionSaveState { missionId = "m01_life_in_sinjar", status = "Active" });
            return d;
        }

        [Test]
        public void RoundTrip_PreservesData()
        {
            _service.Save(1, Sample());
            var result = _service.Load(1);

            Assert.AreEqual(SaveLoadStatus.Ok, result.Status);
            Assert.AreEqual("Sandbox", result.Data.sceneId);
            Assert.AreEqual("cp_01", result.Data.checkpointId);
            Assert.AreEqual("Matou", result.Data.activeCharacter);
            Assert.AreEqual(3f, result.Data.saeed.posZ);
            Assert.AreEqual(90f, result.Data.matou.rotationY);
            Assert.AreEqual("water_bottle", result.Data.inventory[0]);
            Assert.IsTrue(result.Data.GetFlag("met_grandmother"));
            Assert.IsFalse(result.Data.GetFlag("unknown_flag"));
            Assert.AreEqual("m01_life_in_sinjar", result.Data.missions[0].missionId);
            Assert.AreEqual("2026-01-01T00:00:00.0000000Z", result.Data.savedAtUtc);
        }

        [Test]
        public void Load_MissingSlot_ReturnsNotFound()
        {
            Assert.AreEqual(SaveLoadStatus.NotFound, _service.Load(2).Status);
            Assert.IsFalse(_service.HasSave(2));
        }

        [Test]
        public void Load_CorruptedMain_FallsBackToBackup()
        {
            var first = Sample();
            first.checkpointId = "cp_first";
            _service.Save(1, first);

            var second = Sample();
            second.checkpointId = "cp_second";
            _service.Save(1, second); // first becomes the backup

            _storage.Files[SaveService.FileName(1)] = "{ this is not valid json";

            var result = _service.Load(1);
            Assert.AreEqual(SaveLoadStatus.RecoveredFromBackup, result.Status);
            Assert.AreEqual("cp_first", result.Data.checkpointId);
        }

        [Test]
        public void Load_TamperedPayload_FailsChecksum()
        {
            _service.Save(1, Sample());
            var text = _storage.Files[SaveService.FileName(1)];
            _storage.Files[SaveService.FileName(1)] = text.Replace("cp_01", "cp_99");

            Assert.AreEqual(SaveLoadStatus.Corrupted, _service.Load(1).Status);
        }

        [Test]
        public void Load_NewerVersion_IsRejected()
        {
            var ser = new TestJsonSerializer();
            var data = Sample();
            data.version = SaveData.CurrentVersion + 1;
            var payload = ser.Serialize(data);
            _storage.Files[SaveService.FileName(1)] =
                ser.Serialize(new SaveEnvelope { payload = payload, checksum = SaveService.Checksum(payload) });

            Assert.AreEqual(SaveLoadStatus.UnsupportedVersion, _service.Load(1).Status);
        }

        private sealed class AddFlagMigration : ISaveMigration
        {
            public int FromVersion => 0;
            public void Apply(SaveData data) => data.SetFlag("migrated_from_v0", true);
        }

        [Test]
        public void Load_OlderVersion_RunsMigration()
        {
            var ser = new TestJsonSerializer();
            var data = Sample();
            data.version = 0;
            var payload = ser.Serialize(data);
            _storage.Files[SaveService.FileName(1)] =
                ser.Serialize(new SaveEnvelope { payload = payload, checksum = SaveService.Checksum(payload) });

            Assert.AreEqual(SaveLoadStatus.UnsupportedVersion, _service.Load(1).Status, "no migration registered yet");

            _service.RegisterMigration(new AddFlagMigration());
            var result = _service.Load(1);
            Assert.AreEqual(SaveLoadStatus.Ok, result.Status);
            Assert.AreEqual(SaveData.CurrentVersion, result.Data.version);
            Assert.IsTrue(result.Data.GetFlag("migrated_from_v0"));
        }

        [Test]
        public void Delete_RemovesSaveAndBackup()
        {
            _service.Save(1, Sample());
            _service.Save(1, Sample());
            _service.Delete(1);
            Assert.IsFalse(_service.HasSave(1));
        }

        [Test]
        public void InvalidSlot_Throws()
        {
            Assert.Throws<ArgumentOutOfRangeException>(() => _service.Save(SaveService.MaxSlots + 1, Sample()));
            Assert.Throws<ArgumentOutOfRangeException>(() => _service.Load(-1));
        }

        [Test]
        public void Checksum_IsStable()
        {
            Assert.AreEqual(SaveService.Checksum("سنجار"), SaveService.Checksum("سنجار"));
            Assert.AreNotEqual(SaveService.Checksum("a"), SaveService.Checksum("b"));
        }
    }
}
