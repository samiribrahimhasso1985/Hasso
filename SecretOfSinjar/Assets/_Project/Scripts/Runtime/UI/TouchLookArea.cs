using Sinjar.Runtime.Bootstrap;
using UnityEngine;
using UnityEngine.EventSystems;

namespace Sinjar.Runtime.UI
{
    /// <summary>
    /// Invisible area (right part of the screen) where dragging a finger rotates the camera.
    /// Each finger is tracked separately by the EventSystem, so the left thumb can use the
    /// joystick while the right thumb looks around. Works with the mouse in the editor too.
    /// </summary>
    public sealed class TouchLookArea : MonoBehaviour, IBeginDragHandler, IDragHandler
    {
        public void OnBeginDrag(PointerEventData eventData) { }

        public void OnDrag(PointerEventData eventData)
        {
            if (GameServices.IsReady) GameServices.Input.AddTouchLook(eventData.delta);
        }
    }
}
