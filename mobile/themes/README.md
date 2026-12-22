# Create a Napstr theme

Open [editor.html](editor.html) locally in a browser. It runs offline and needs no
build tools. Choose a layout first, then set the palette, spacing and font.
Download the JSON and open **☰ → Themes → Import theme** on the phone. Select
the file and confirm the preview name. To start from a theme already on your
phone, use **Export current theme** and load it in the editor. The editor is a
separate design tool. The Android app uses native controls throughout.

[Try Night Train](night-train.json), an amber variation on the Winamp layout.
You can share the JSON by itself. To replace your design, import the same name
and confirm replacement. To remove one, select that custom theme and reopen
the Themes menu. The four built-in themes cannot be replaced.

## Format version 1

UTF-8 JSON, at most 16 KiB, up to 32 installed designs. A minimal example is

```json
{
  "version": 1,
  "name": "Orchard",
  "base": "modern",
  "gap": 12,
  "colors": {"accent": "#9AE498", "header": "#183C32"}
}
```

The four required fields are version, name (1–40 characters), base and colors.
Omitted color roles inherit the chosen layout. Use #RRGGBB with opaque colors.
The loader rejects unknown keys and malformed values. No scripts, fonts,
external assets, resource IDs or URLs are loaded from theme files.

| Setting | Meaning |
| --- | --- |
| base | modern, classic, amp or wave |
| gap | 0–18 dp between browsing controls |
| radius | 0–28 dp corner radius of modern buttons |
| rail | Media Player navigation width on wide screens, 112–178 dp (default 144) |
| share | Media Player queue percentage of the remaining wide workspace, 24–43 (default 38). Clamped to 160–390 dp for readability. |
| font | sans-serif, sans-serif-condensed, serif, monospace |
| background, panel | Surfaces and control surrounds |
| text, secondary | Primary and supporting text |
| accent | Selection, status and playback text |
| header | Header or top gradient |
| metal, buttonText | Retro button face and symbols |
| display | Retro displays and meter background |
| trim | Decorative rail or outer frame |

Some roles are layout-specific. The editor previews colors, not exact Android
geometry. Test text contrast, button states, search, playlists and Player on
your target device. For a new layout in Kotlin, see Themes.kt, Skins.kt,
Chrome.kt and RetroPlayer.kt in the native app sources.
