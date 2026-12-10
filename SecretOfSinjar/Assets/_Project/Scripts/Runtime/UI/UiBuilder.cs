using Sinjar.Runtime.Localization;
using TMPro;
using UnityEngine;
using UnityEngine.EventSystems;
using UnityEngine.Events;
using UnityEngine.InputSystem.UI;
using UnityEngine.UI;

namespace Sinjar.Runtime.UI
{
    /// <summary>
    /// Builds uGUI screens from code. Used while the project has no editor-authored UI
    /// (the project is developed and built remotely). Final art-directed screens can replace
    /// these later without touching gameplay code.
    /// Layout reference: 1920×1080 landscape, scaled to any phone/tablet.
    /// </summary>
    public static class UiBuilder
    {
        public static readonly Color Parchment = new Color(0.93f, 0.89f, 0.80f);
        public static readonly Color Ink = new Color(0.17f, 0.14f, 0.10f);
        public static readonly Color Leather = new Color(0.45f, 0.32f, 0.20f);
        public static readonly Color ButtonFill = new Color(0.98f, 0.95f, 0.88f, 0.92f);
        public static readonly Color TouchFill = new Color(1f, 1f, 1f, 0.28f);

        private static Sprite _circle;

        public static Canvas CreateCanvas(string name, int sortingOrder = 0)
        {
            EnsureEventSystem();
            var go = new GameObject(name, typeof(RectTransform), typeof(Canvas), typeof(CanvasScaler), typeof(GraphicRaycaster));
            var canvas = go.GetComponent<Canvas>();
            canvas.renderMode = RenderMode.ScreenSpaceOverlay;
            canvas.sortingOrder = sortingOrder;
            var scaler = go.GetComponent<CanvasScaler>();
            scaler.uiScaleMode = CanvasScaler.ScaleMode.ScaleWithScreenSize;
            scaler.referenceResolution = new Vector2(1920, 1080);
            scaler.matchWidthOrHeight = 0.5f;
            return canvas;
        }

        public static void EnsureEventSystem()
        {
            if (Object.FindFirstObjectByType<EventSystem>() != null) return;
            var es = new GameObject("EventSystem", typeof(EventSystem), typeof(InputSystemUIInputModule));
            Object.DontDestroyOnLoad(es);
        }

        /// <summary>Full-screen child that respects notches / rounded corners.</summary>
        public static RectTransform SafeArea(Transform parent)
        {
            var rt = Rect(parent, "SafeArea");
            Stretch(rt);
            rt.gameObject.AddComponent<SafeAreaFitter>();
            return rt;
        }

        public static RectTransform Rect(Transform parent, string name)
        {
            var go = new GameObject(name, typeof(RectTransform));
            go.transform.SetParent(parent, false);
            return (RectTransform)go.transform;
        }

        public static void Stretch(RectTransform rt)
        {
            rt.anchorMin = Vector2.zero;
            rt.anchorMax = Vector2.one;
            rt.offsetMin = Vector2.zero;
            rt.offsetMax = Vector2.zero;
        }

        /// <summary>Anchor at a normalised point of the parent, with a fixed size in reference pixels.</summary>
        public static void Place(RectTransform rt, Vector2 anchor, Vector2 size, Vector2 offset = default)
        {
            rt.anchorMin = rt.anchorMax = anchor;
            rt.pivot = anchor;
            rt.sizeDelta = size;
            rt.anchoredPosition = offset;
        }

        public static Image Panel(Transform parent, string name, Color color)
        {
            var rt = Rect(parent, name);
            var img = rt.gameObject.AddComponent<Image>();
            img.color = color;
            return img;
        }

        public static TMP_Text Label(Transform parent, string key, float size, Color color,
            TextAlignmentOptions align = TextAlignmentOptions.Center)
        {
            var rt = Rect(parent, "Label_" + key);
            var text = rt.gameObject.AddComponent<TextMeshProUGUI>();
            text.font = FontLibrary.Default;
            text.fontSize = size;
            text.color = color;
            text.alignment = align;
            text.enableWordWrapping = true;
            text.raycastTarget = false;
            var loc = rt.gameObject.AddComponent<LocalizedText>();
            loc.Key = key;
            return text;
        }

        public static Button TextButton(Transform parent, string key, UnityAction onClick, float fontSize = 46f)
        {
            var img = Panel(parent, "Button_" + key, ButtonFill);
            var outline = img.gameObject.AddComponent<Outline>();
            outline.effectColor = Leather;
            outline.effectDistance = new Vector2(3, -3);
            var button = img.gameObject.AddComponent<Button>();
            button.targetGraphic = img;
            var colors = button.colors;
            colors.pressedColor = new Color(0.85f, 0.78f, 0.65f);
            colors.disabledColor = new Color(0.8f, 0.8f, 0.8f, 0.5f);
            button.colors = colors;
            if (onClick != null) button.onClick.AddListener(onClick);

            var label = Label(img.transform, key, fontSize, Ink);
            Stretch((RectTransform)label.transform);
            return button;
        }

        public static Image PortraitImage(Transform parent, string resourcePath, string name)
        {
            var img = Panel(parent, name, Color.white);
            var tex = Resources.Load<Texture2D>(resourcePath);
            if (tex != null)
            {
                img.sprite = Sprite.Create(tex, new Rect(0, 0, tex.width, tex.height), new Vector2(0.5f, 0.5f));
                img.preserveAspect = true;
            }
            else
            {
                Debug.LogWarning("[UI] Missing portrait " + resourcePath);
            }
            return img;
        }

        /// <summary>Procedural anti-aliased circle (no texture asset needed) for joystick and round buttons.</summary>
        public static Sprite Circle
        {
            get
            {
                if (_circle != null) return _circle;
                const int size = 128;
                var tex = new Texture2D(size, size, TextureFormat.RGBA32, false) { wrapMode = TextureWrapMode.Clamp };
                var pixels = new Color32[size * size];
                float r = size / 2f - 1f;
                for (int y = 0; y < size; y++)
                for (int x = 0; x < size; x++)
                {
                    float d = Vector2.Distance(new Vector2(x + 0.5f, y + 0.5f), new Vector2(size / 2f, size / 2f));
                    byte a = (byte)(Mathf.Clamp01(r - d + 0.5f) * 255);
                    pixels[y * size + x] = new Color32(255, 255, 255, a);
                }
                tex.SetPixels32(pixels);
                tex.Apply(false, true);
                _circle = Sprite.Create(tex, new Rect(0, 0, size, size), new Vector2(0.5f, 0.5f));
                return _circle;
            }
        }

        [RuntimeInitializeOnLoadMethod(RuntimeInitializeLoadType.SubsystemRegistration)]
        private static void ResetStatics() => _circle = null;
    }
}
