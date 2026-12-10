using NUnit.Framework;
using Sinjar.Core.Characters;
using Sinjar.Core.Events;
using Sinjar.Core.Settings;

namespace Sinjar.Tests
{
    public class EventBusTests
    {
        [Test]
        public void Publish_ReachesSubscribers_AndUnsubscribeWorks()
        {
            var bus = new EventBus();
            int calls = 0;
            CharacterId last = CharacterId.Saeed;
            System.Action<ActiveCharacterChangedEvent> handler = e => { calls++; last = e.Current; };

            bus.Subscribe(handler);
            bus.Subscribe(handler); // duplicate ignored
            bus.Publish(new ActiveCharacterChangedEvent(CharacterId.Saeed, CharacterId.Matou));
            Assert.AreEqual(1, calls);
            Assert.AreEqual(CharacterId.Matou, last);

            bus.Unsubscribe(handler);
            bus.Publish(new ActiveCharacterChangedEvent(CharacterId.Matou, CharacterId.Saeed));
            Assert.AreEqual(1, calls);
        }

        [Test]
        public void Handler_CanUnsubscribeDuringPublish()
        {
            var bus = new EventBus();
            int calls = 0;
            System.Action<GameSavedEvent> handler = null;
            handler = e => { calls++; bus.Unsubscribe(handler); };
            bus.Subscribe(handler);
            bus.Publish(new GameSavedEvent(0));
            bus.Publish(new GameSavedEvent(0));
            Assert.AreEqual(1, calls);
        }
    }

    public class CharacterDefinitionTests
    {
        [Test]
        public void Definitions_MatchModelSheets()
        {
            Assert.AreEqual(13, CharacterDefinitions.Saeed.Age);
            Assert.AreEqual(142, CharacterDefinitions.Saeed.HeightCm);
            Assert.AreEqual(15, CharacterDefinitions.Matou.Age);
            Assert.AreEqual(156, CharacterDefinitions.Matou.HeightCm);
            Assert.AreEqual(1.56f, CharacterDefinitions.Matou.HeightMeters, 0.0001f);
            Assert.AreEqual(CharacterId.Matou, CharacterDefinitions.Other(CharacterId.Saeed));
            Assert.AreEqual(2, CharacterDefinitions.All.Count);
        }
    }

    public class QualityHeuristicsTests
    {
        [Test]
        public void Recommend_ByDeviceClass()
        {
            Assert.AreEqual(QualityTier.Low, QualityHeuristics.Recommend(2048, 4, 512));
            Assert.AreEqual(QualityTier.Medium, QualityHeuristics.Recommend(4096, 8, 1024));
            Assert.AreEqual(QualityTier.High, QualityHeuristics.Recommend(8192, 8, 3000));
        }

        [Test]
        public void FrameRate_60OnlyOnHighWhenAllowed()
        {
            Assert.AreEqual(30, QualityHeuristics.TargetFrameRate(QualityTier.Medium, true));
            Assert.AreEqual(30, QualityHeuristics.TargetFrameRate(QualityTier.High, false));
            Assert.AreEqual(60, QualityHeuristics.TargetFrameRate(QualityTier.High, true));
        }
    }
}
