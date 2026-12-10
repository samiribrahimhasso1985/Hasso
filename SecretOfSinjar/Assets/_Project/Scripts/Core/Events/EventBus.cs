using System;
using System.Collections.Generic;

namespace Sinjar.Core.Events
{
    /// <summary>
    /// Typed publish/subscribe bus. Systems communicate through events instead of
    /// holding direct references to each other (missions, UI, audio, save...).
    /// Not thread-safe: use from the main thread only.
    /// </summary>
    public sealed class EventBus
    {
        private readonly Dictionary<Type, List<Delegate>> _handlers = new Dictionary<Type, List<Delegate>>();

        public void Subscribe<T>(Action<T> handler)
        {
            if (handler == null) throw new ArgumentNullException(nameof(handler));
            if (!_handlers.TryGetValue(typeof(T), out var list))
            {
                list = new List<Delegate>();
                _handlers[typeof(T)] = list;
            }
            if (!list.Contains(handler)) list.Add(handler);
        }

        public void Unsubscribe<T>(Action<T> handler)
        {
            if (handler == null) return;
            if (_handlers.TryGetValue(typeof(T), out var list)) list.Remove(handler);
        }

        public void Publish<T>(T evt)
        {
            if (!_handlers.TryGetValue(typeof(T), out var list) || list.Count == 0) return;
            // Copy so handlers may (un)subscribe while being invoked.
            var snapshot = list.ToArray();
            foreach (var d in snapshot) ((Action<T>)d)(evt);
        }

        public int SubscriberCount<T>() =>
            _handlers.TryGetValue(typeof(T), out var list) ? list.Count : 0;

        public void Clear() => _handlers.Clear();
    }
}
