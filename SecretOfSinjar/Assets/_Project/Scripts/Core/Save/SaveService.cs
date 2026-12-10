using System;
using System.Collections.Generic;
using System.Text;

namespace Sinjar.Core.Save
{
    public enum SaveLoadStatus
    {
        Ok,
        RecoveredFromBackup,
        NotFound,
        Corrupted,
        UnsupportedVersion
    }

    public readonly struct SaveLoadResult
    {
        public readonly SaveLoadStatus Status;
        public readonly SaveData Data;
        public SaveLoadResult(SaveLoadStatus status, SaveData data) { Status = status; Data = data; }
        public bool Success => Status == SaveLoadStatus.Ok || Status == SaveLoadStatus.RecoveredFromBackup;
    }

    /// <summary>
    /// Slot-based saving with checksums, one rolling backup per slot and versioned migrations.
    /// Slot 0 is the autosave/checkpoint slot; 1..MaxSlots are manual slots.
    /// </summary>
    public sealed class SaveService
    {
        public const int AutoSaveSlot = 0;
        public const int MaxSlots = 3;

        private readonly ISaveStorage _storage;
        private readonly ISaveSerializer _serializer;
        private readonly Dictionary<int, ISaveMigration> _migrations = new Dictionary<int, ISaveMigration>();
        private readonly Func<DateTime> _clock;

        public SaveService(ISaveStorage storage, ISaveSerializer serializer, Func<DateTime> clock = null)
        {
            _storage = storage ?? throw new ArgumentNullException(nameof(storage));
            _serializer = serializer ?? throw new ArgumentNullException(nameof(serializer));
            _clock = clock ?? (() => DateTime.UtcNow);
        }

        public void RegisterMigration(ISaveMigration migration) => _migrations[migration.FromVersion] = migration;

        public static string FileName(int slot) => $"slot{ValidateSlot(slot)}.sav";
        public static string BackupName(int slot) => $"slot{ValidateSlot(slot)}.bak";

        public bool HasSave(int slot) => _storage.Exists(FileName(slot)) || _storage.Exists(BackupName(slot));

        public void Save(int slot, SaveData data)
        {
            if (data == null) throw new ArgumentNullException(nameof(data));
            data.version = SaveData.CurrentVersion;
            data.savedAtUtc = _clock().ToString("o");

            var payload = _serializer.Serialize(data);
            var envelope = new SaveEnvelope { payload = payload, checksum = Checksum(payload) };
            var text = _serializer.Serialize(envelope);

            var file = FileName(slot);
            // Keep the previous good save as a backup before overwriting.
            if (_storage.Exists(file) && TryReadEnvelope(file, out _))
                _storage.Write(BackupName(slot), _storage.Read(file));

            _storage.Write(file, text);
        }

        public SaveLoadResult Load(int slot)
        {
            var file = FileName(slot);
            var backup = BackupName(slot);

            if (!_storage.Exists(file) && !_storage.Exists(backup))
                return new SaveLoadResult(SaveLoadStatus.NotFound, null);

            if (TryLoadFrom(file, out var data, out var status))
                return new SaveLoadResult(status, data);

            if (status == SaveLoadStatus.UnsupportedVersion)
                return new SaveLoadResult(status, null);

            if (TryLoadFrom(backup, out data, out var backupStatus))
                return new SaveLoadResult(SaveLoadStatus.RecoveredFromBackup, data);

            return new SaveLoadResult(
                backupStatus == SaveLoadStatus.UnsupportedVersion ? backupStatus : SaveLoadStatus.Corrupted, null);
        }

        public void Delete(int slot)
        {
            _storage.Delete(FileName(slot));
            _storage.Delete(BackupName(slot));
        }

        private bool TryLoadFrom(string name, out SaveData data, out SaveLoadStatus status)
        {
            data = null;
            status = SaveLoadStatus.Corrupted;
            if (!_storage.Exists(name)) { status = SaveLoadStatus.NotFound; return false; }
            if (!TryReadEnvelope(name, out var envelope)) return false;

            try { data = _serializer.Deserialize<SaveData>(envelope.payload); }
            catch (Exception) { data = null; }
            if (data == null) return false;

            if (data.version > SaveData.CurrentVersion) { status = SaveLoadStatus.UnsupportedVersion; data = null; return false; }

            while (data.version < SaveData.CurrentVersion)
            {
                if (!_migrations.TryGetValue(data.version, out var migration))
                {
                    status = SaveLoadStatus.UnsupportedVersion;
                    data = null;
                    return false;
                }
                migration.Apply(data);
                data.version++;
            }

            status = SaveLoadStatus.Ok;
            return true;
        }

        private bool TryReadEnvelope(string name, out SaveEnvelope envelope)
        {
            envelope = null;
            string text;
            try { text = _storage.Read(name); }
            catch (Exception) { return false; }
            if (string.IsNullOrEmpty(text)) return false;

            try { envelope = _serializer.Deserialize<SaveEnvelope>(text); }
            catch (Exception) { return false; }

            return envelope != null
                   && !string.IsNullOrEmpty(envelope.payload)
                   && envelope.checksum == Checksum(envelope.payload);
        }

        private static int ValidateSlot(int slot)
        {
            if (slot < 0 || slot > MaxSlots) throw new ArgumentOutOfRangeException(nameof(slot), slot, "Invalid save slot");
            return slot;
        }

        /// <summary>FNV-1a 64-bit over UTF-8. Detects corruption, not tampering.</summary>
        public static string Checksum(string text)
        {
            const ulong offset = 14695981039346656037UL;
            const ulong prime = 1099511628211UL;
            ulong hash = offset;
            foreach (var b in Encoding.UTF8.GetBytes(text ?? ""))
            {
                hash ^= b;
                hash *= prime;
            }
            return hash.ToString("x16");
        }
    }
}
