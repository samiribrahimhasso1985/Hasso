using NUnit.Framework;
using Sinjar.Core.Characters;

namespace Sinjar.Tests
{
    public class PartyStateTests
    {
        [Test]
        public void Switch_AlternatesHeroes_AndRaisesEvent()
        {
            var party = new PartyState(CharacterId.Saeed, cooldownSeconds: 0.5f);
            CharacterId? from = null, to = null;
            party.Switched += (a, b) => { from = a; to = b; };

            Assert.AreEqual(SwitchResult.Switched, party.TrySwitch(1f));
            Assert.AreEqual(CharacterId.Matou, party.Active);
            Assert.AreEqual(CharacterId.Saeed, party.Inactive);
            Assert.AreEqual(CharacterId.Saeed, from);
            Assert.AreEqual(CharacterId.Matou, to);

            Assert.AreEqual(SwitchResult.Switched, party.TrySwitch(2f));
            Assert.AreEqual(CharacterId.Saeed, party.Active);
        }

        [Test]
        public void Switch_RespectsCooldown()
        {
            var party = new PartyState(CharacterId.Saeed, 0.5f);
            Assert.AreEqual(SwitchResult.Switched, party.TrySwitch(10f));
            Assert.AreEqual(SwitchResult.OnCooldown, party.TrySwitch(10.2f));
            Assert.AreEqual(CharacterId.Matou, party.Active);
            Assert.IsTrue(party.CanSwitch(10.5f));
            Assert.AreEqual(SwitchResult.Switched, party.TrySwitch(10.5f));
        }

        [Test]
        public void Blockers_PreventSwitching_UntilAllRemoved()
        {
            var party = new PartyState();
            party.Block("cutscene");
            party.Block("puzzle_matou_only");
            Assert.AreEqual(SwitchResult.Blocked, party.TrySwitch(5f));

            party.Unblock("cutscene");
            Assert.AreEqual(SwitchResult.Blocked, party.TrySwitch(5f));

            party.Unblock("puzzle_matou_only");
            Assert.IsFalse(party.IsBlocked);
            Assert.AreEqual(SwitchResult.Switched, party.TrySwitch(5f));
        }

        [Test]
        public void ForceActive_IgnoresBlockers_ForLoadingSaves()
        {
            var party = new PartyState(CharacterId.Saeed);
            party.Block("cutscene");
            int events = 0;
            party.Switched += (a, b) => events++;

            party.ForceActive(CharacterId.Matou);
            party.ForceActive(CharacterId.Matou); // no-op
            Assert.AreEqual(CharacterId.Matou, party.Active);
            Assert.AreEqual(1, events);
        }

        [Test]
        public void InvalidArguments_Throw()
        {
            Assert.Throws<System.ArgumentOutOfRangeException>(() => new PartyState(CharacterId.Saeed, -1f));
            Assert.Throws<System.ArgumentException>(() => new PartyState().Block(""));
        }
    }
}
